package pn.torn.goldeneye.configuration;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import pn.torn.goldeneye.base.exception.BizException;
import pn.torn.goldeneye.base.torn.TornApi;
import pn.torn.goldeneye.base.torn.TornReqParam;
import pn.torn.goldeneye.base.torn.TornReqParamV2;
import pn.torn.goldeneye.configuration.ratelimit.TornApiPriorityContext;
import pn.torn.goldeneye.configuration.ratelimit.TornApiRateLimiter;
import pn.torn.goldeneye.configuration.ratelimit.TornApiRequestPriority;
import pn.torn.goldeneye.constants.bot.BotConstants;
import pn.torn.goldeneye.constants.torn.TornConstants;
import pn.torn.goldeneye.constants.torn.enums.key.TornApiErrorCodeEnum;
import pn.torn.goldeneye.repository.model.setting.TornApiKeyDO;
import pn.torn.goldeneye.torn.manager.torn.TornApiKeySecurityNoticeManager;
import pn.torn.goldeneye.utils.JsonUtils;

import java.time.Duration;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * Torn Api请求实现类
 * <p>
 * 请求的耗时边界由两层重试共同构成：Key轮换与单Key内的HTTP重试共用同一份时间预算
 * （{@link TornConstants#HTTP_RETRY_BUDGET_MS}），预算耗尽即放弃，避免外部依赖故障时
 * 单次逻辑请求出现"轮换次数 x HTTP次数 x 单次超时"的乘法放大。
 * <p>
 * v2客户端直接启用真实HTTP状态码（{@code X-Http-Status-Codes: true}），同时兼容既有
 * HTTP 200 + 错误报文：4xx/5xx通过 {@link RestClientResponseException} 统一还原为响应实体后
 * 按错误码与HTTP状态码分类处理，永久性4xx直接终止，不再无意义轮换Key放大请求。
 *
 * @author Bai
 * @version 1.10.1
 * @since 2025.07.22
 */
@Slf4j
class TornApiImpl implements TornApi {
    private final TornApiKeyConfig apiKeyConfig;
    private final TornApiKeySecurityNoticeManager apiKeySecurityNoticeManager;
    private final BackoffSleeper backoffSleeper;
    private final TornApiRateLimiter rateLimiter;
    private final LongSupplier nanoClock;
    /**
     * Web请求
     */
    private final RestClient restClient;
    /**
     * Web请求, api v2版本
     */
    private final RestClient restClientV2;

    TornApiImpl(TornApiKeyConfig apiKeyConfig,
                TornApiKeySecurityNoticeManager apiKeySecurityNoticeManager,
                ClientHttpRequestFactory requestFactory,
                BackoffSleeper backoffSleeper,
                TornApiRateLimiter rateLimiter) {
        this(apiKeyConfig, apiKeySecurityNoticeManager, requestFactory, backoffSleeper, rateLimiter,
                System::nanoTime);
    }

    /**
     * 创建Torn Api请求实现，允许注入退避等待策略、限流器与单调时钟。
     *
     * @param apiKeyConfig                API Key配置
     * @param apiKeySecurityNoticeManager API Key安全通知管理器
     * @param requestFactory              带连接/读取/交换超时的请求工厂，两个版本共用同一实例
     * @param backoffSleeper              重试退避等待策略，生产使用 {@link Thread#sleep(long)}
     * @param rateLimiter                 双层滑动窗口限流器
     * @param nanoClock                   单调纳秒时钟，测试可注入可控时钟
     */
    TornApiImpl(TornApiKeyConfig apiKeyConfig,
                TornApiKeySecurityNoticeManager apiKeySecurityNoticeManager,
                ClientHttpRequestFactory requestFactory,
                BackoffSleeper backoffSleeper,
                TornApiRateLimiter rateLimiter,
                LongSupplier nanoClock) {
        this.apiKeyConfig = apiKeyConfig;
        this.apiKeySecurityNoticeManager = apiKeySecurityNoticeManager;
        this.backoffSleeper = backoffSleeper;
        this.rateLimiter = rateLimiter;
        this.nanoClock = nanoClock;
        this.restClient = RestClient.builder()
                .baseUrl(TornConstants.BASE_URL)
                .defaultHeader(HttpHeaders.ACCEPT, "application/json")
                .requestFactory(requestFactory)
                .build();
        this.restClientV2 = RestClient.builder()
                .baseUrl(TornConstants.BASE_URL_V2)
                .defaultHeader(HttpHeaders.ACCEPT, "application/json")
                .defaultHeader(TornConstants.HTTP_HEADER_X_HTTP_STATUS_CODES,
                        TornConstants.HTTP_HEADER_X_HTTP_STATUS_CODES_VALUE)
                .requestFactory(requestFactory)
                .build();
        apiKeyConfig.reloadKeyData();
    }

    @Override
    public <T> T sendRequest(TornReqParam param, TornApiKeyDO apiKey, Class<T> responseType) {
        RequestBudget budget = new RequestBudget(backoffSleeper, nanoClock);
        TornApiRequestPriority priority = TornApiPriorityContext.current();
        TornApiRequestExecutor executor = key -> executeV1Request(param, key, priority, budget);
        return executeWithKeyManagement(executor, apiKey, param.uri(), responseType, false, 0L, budget).result();
    }

    @Override
    public <T> T sendRequest(TornReqParam param, Class<T> responseType) {
        RequestBudget budget = new RequestBudget(backoffSleeper, nanoClock);
        TornApiRequestPriority priority = TornApiPriorityContext.current();
        TornApiRequestExecutor executor = key -> executeV1Request(param, key, priority, budget);
        return executeWithRetry(executor, param.uri(), 0L, false, responseType, budget);
    }

    @Override
    public <T> T sendRequest(TornReqParamV2 param, Class<T> responseType) {
        return sendRequest(0L, param, responseType);
    }

    @Override
    public <T> T sendRequest(long factionId, TornReqParamV2 param, Class<T> responseType) {
        RequestBudget budget = new RequestBudget(backoffSleeper, nanoClock);
        TornApiRequestPriority priority = resolvePriority(param);
        TornApiRequestExecutor executor = key -> executeV2Request(param, key, priority, budget);
        return executeWithRetry(executor, param.uri(), factionId, param.needFactionAccess(), responseType, budget);
    }

    @Override
    public <T> T sendRequest(TornReqParamV2 param, TornApiKeyDO apiKey, Class<T> responseType) {
        RequestBudget budget = new RequestBudget(backoffSleeper, nanoClock);
        TornApiRequestPriority priority = resolvePriority(param);
        TornApiRequestExecutor executor = key -> executeV2Request(param, key, priority, budget);
        return executeWithKeyManagement(executor, apiKey, param.uri(), responseType, false, 0L, budget).result();
    }

    /**
     * 解析请求优先级，取请求参数优先级与当前线程上下文优先级的较高者。
     *
     * @param param 请求参数
     * @return 生效的请求优先级
     */
    private TornApiRequestPriority resolvePriority(TornReqParamV2 param) {
        TornApiRequestPriority contextPriority = TornApiPriorityContext.current();
        if (contextPriority == TornApiRequestPriority.HIGH) {
            return contextPriority;
        }
        return param.priority();
    }

    /**
     * 执行 V1 API 请求
     */
    private ResponseEntity<String> executeV1Request(TornReqParam param, TornApiKeyDO apiKey,
                                                    TornApiRequestPriority priority, RequestBudget budget) {
        if (!acquirePermit(apiKey, priority, param.uri(), budget)) {
            return null;
        }
        String uriWithParam = param.uri() + "/" +
                (param.getId() == null ? "" : param.getId()) +
                "?selections=" + param.getSection() +
                "&key=" + apiKey.getApiKey() +
                "&comment=golden-eye";
        try {
            return restClient.method(HttpMethod.GET)
                    .uri(uriWithParam)
                    .retrieve()
                    .toEntity(String.class);
        } catch (RestClientResponseException e) {
            return toResponseEntity(e);
        }
    }

    /**
     * 执行 V2 API 请求
     */
    private ResponseEntity<String> executeV2Request(TornReqParamV2 param, TornApiKeyDO apiKey,
                                                    TornApiRequestPriority priority, RequestBudget budget) {
        UriComponentsBuilder uriBuilder = UriComponentsBuilder.fromUriString(param.uri());
        MultiValueMap<String, String> paramMap = param.buildReqParam();
        paramMap.put("comment", List.of("golden-eye"));
        uriBuilder.queryParams(paramMap);
        String finalUri = uriBuilder.encode().build().toUriString();
        RestClient.RequestBodySpec reqSpec = restClientV2.method(HttpMethod.GET).uri(finalUri);

        if (apiKey != null) {
            reqSpec = reqSpec.header("Authorization", "ApiKey " + apiKey.getApiKey());
        }
        return executeWithHttpRetry(reqSpec, apiKey, priority, param.uri(), budget);
    }

    /**
     * 外发请求前申请滑动窗口配额；获取失败时标记预算已终止并记录告警。
     *
     * @param apiKey   本次请求使用的 Key，可为 null
     * @param priority 请求优先级
     * @param uri      请求路径（日志定位用）
     * @param budget   本次逻辑请求的重试预算
     * @return true 表示已获得配额，可继续外发请求
     */
    private boolean acquirePermit(TornApiKeyDO apiKey, TornApiRequestPriority priority,
                                  String uri, RequestBudget budget) {
        String keyIdentifier = TornApiRateLimiter.resolveKeyIdentifier(
                apiKey == null ? null : apiKey.getUserId(),
                apiKey == null ? null : apiKey.getId(),
                apiKey == null ? null : apiKey.getApiKey());
        long waitStartNanos = nanoClock.getAsLong();
        long maxWaitMillis = priority == TornApiRequestPriority.HIGH
                ? budget.remainingMillis()
                : TornConstants.API_RATE_LIMIT_NORMAL_WAIT_MS;
        boolean acquired = rateLimiter.acquire(keyIdentifier, priority, maxWaitMillis);
        if (acquired && priority == TornApiRequestPriority.NORMAL) {
            budget.excludeRateLimitWait(Math.max(0L, nanoClock.getAsLong() - waitStartNanos));
        }
        if (acquired) {
            return true;
        }
        budget.markPermitDenied();
        log.warn("Torn API限流等待超时或预算不足，放弃本次请求 [优先级:{}, 路径:{}, Key ID:{}]",
                priority, uri, apiKey == null ? null : apiKey.getId());
        return false;
    }

    /**
     * 带 Key 轮换的请求执行：每轮按时间预算与 HTTP 尝试次数收敛，预算耗尽即放弃。
     * <p>
     * Key轮换与HTTP重试共用同一份 {@link RequestBudget}，禁止各层各给一份预算，
     * 否则层数乘以每层预算会重新变成乘法放大。
     *
     * @param executor          单次请求执行器
     * @param uri               请求路径（日志定位用）
     * @param factionId         帮派ID，0表示请求本身与帮派无关
     * @param needFactionAccess 是否需要帮派权限
     * @param responseType      响应类型
     * @param budget            本次逻辑请求的重试预算
     * @param <T>               响应类型
     * @return 响应对象，重试耗尽或无可用的Key时返回null
     */
    private <T> T executeWithRetry(TornApiRequestExecutor executor, String uri, long factionId,
                                   boolean needFactionAccess, Class<T> responseType, RequestBudget budget) {
        int rotation = 0;
        boolean retryable = !budget.exhausted();
        while (retryable && rotation < TornConstants.HTTP_KEY_ROTATION_COUNT) {
            TornApiKeyDO apiKey = (factionId == 0L)
                    ? apiKeyConfig.getEnableKey()
                    : apiKeyConfig.getFactionKey(factionId, needFactionAccess);
            if (apiKey == null) {
                log.warn("无法获取可用的API Key (帮派ID: {}), 终止请求。", factionId);
                return null;
            }

            ApiResponseResult<T> responseResult = executeWithKeyManagement(executor, apiKey, uri,
                    responseType, true, factionId, budget);
            if (!responseResult.shouldRetry()) {
                return responseResult.result();
            }
            rotation++;
            budget.recordKeyRotation();
            log.warn("第 {}/{} 轮Key轮换重试, uri={}, elapsedMs={}",
                    rotation, TornConstants.HTTP_KEY_ROTATION_COUNT, uri, budget.elapsedMillis());
            retryable = rotation < TornConstants.HTTP_KEY_ROTATION_COUNT && budget.pause();
        }
        log.error("Torn请求 {} 重试后仍然失败, keyRotationCount={}, httpAttemptCount={}, elapsedMs={}, lastCause={}",
                uri, budget.keyRotationCount(), budget.httpAttemptCount(), budget.elapsedMillis(),
                budget.lastCauseName());
        return null;
    }

    /**
     * 核心执行方法：统一的 Key 管理和异常处理
     */
    private <T> ApiResponseResult<T> executeWithKeyManagement(TornApiRequestExecutor executor, TornApiKeyDO apiKey,
                                                              String uri, Class<T> responseType,
                                                              boolean isRetryContext, long factionId,
                                                              RequestBudget budget) {
        try {
            ResponseEntity<String> response = executor.execute(apiKey);
            TornApiRequestContext context = new TornApiRequestContext(uri, apiKey, response);

            ApiResponseResult<T> result = processResponse(context, responseType, factionId, budget);
            apiKeyConfig.returnKey(apiKey);
            return result;
        } catch (BizException e) {
            handleBizException(e, apiKey, isRetryContext);
            throw e;
        } catch (Exception e) {
            log.error("请求Torn API时发生未知错误", e);
            apiKeyConfig.returnKey(apiKey);
            return ApiResponseResult.retry();
        }
    }

    /**
     * 处理业务异常
     */
    private void handleBizException(BizException e, TornApiKeyDO apiKey, boolean isRetryContext) {
        if (e.getCode() == BotConstants.EX_INVALID_KEY && apiKey != null) {
            if (!isRetryContext) {
                log.warn("调用者指定的API Key(ID:{}) 已失效，将作废该Key并向上抛出异常。", apiKey.getId());
            }
            apiKeyConfig.invalidateKey(apiKey);
        } else {
            apiKeyConfig.returnKey(apiKey);
        }
    }

    /**
     * HTTP 层面的重试：网络错误与 5xx 在尝试次数与时间预算内自愈；
     * 4xx 不做同Key重复重试，直接返回响应实体交由上层分类处理。
     *
     * @param reqSpec  待执行的请求
     * @param apiKey   本次请求使用的 Key，可为 null
     * @param priority 请求优先级
     * @param uri      请求路径（日志定位用）
     * @param budget   本次逻辑请求的重试预算
     * @return 响应实体；尝试次数用尽、预算耗尽或限流等待失败时返回null
     */
    private ResponseEntity<String> executeWithHttpRetry(RestClient.RequestBodySpec reqSpec, TornApiKeyDO apiKey,
                                                        TornApiRequestPriority priority, String uri,
                                                        RequestBudget budget) {
        for (int attempt = 1; attempt <= TornConstants.HTTP_ATTEMPT_COUNT; attempt++) {
            if (budget.exhausted()) {
                return null;
            }
            if (!acquirePermit(apiKey, priority, uri, budget)) {
                return null;
            }
            budget.recordHttpAttempt();
            try {
                return reqSpec.retrieve().toEntity(String.class);
            } catch (RestClientResponseException e) {
                ResponseEntity<String> response = handleResponseException(e, attempt, budget);
                if (response != null) {
                    return response;
                }
            } catch (Exception e) {
                if (!handleTransientException(e, attempt, budget)) {
                    return null;
                }
            }
        }
        return null;
    }

    /**
     * 处理 RestClient 暴露的 4xx/5xx 响应异常：4xx 立即返回响应实体交给上层分类；
     * 5xx 在尝试次数与预算允许时继续重试，否则返回最后一次响应实体。
     *
     * @param e       RestClient 响应异常
     * @param attempt 当前HTTP尝试序号（从1开始）
     * @param budget  本次逻辑请求的重试预算
     * @return 需要终止本次单KeyHTTP重试时返回响应实体；可继续重试时返回null
     */
    private ResponseEntity<String> handleResponseException(RestClientResponseException e, int attempt,
                                                           RequestBudget budget) {
        budget.recordFailure(e);
        ResponseEntity<String> response = toResponseEntity(e);
        if (!e.getStatusCode().is5xxServerError()) {
            return response;
        }
        log.warn("第{}次请求Torn API返回服务端错误 [HTTP状态码:{}], httpAttemptCount={}, elapsedMs={}",
                attempt, e.getStatusCode().value(), budget.httpAttemptCount(), budget.elapsedMillis());
        if (attempt == TornConstants.HTTP_ATTEMPT_COUNT || !budget.pause()) {
            return response;
        }
        return null;
    }

    /**
     * 处理网络/超时等非HTTP响应异常：在尝试次数与预算允许时继续重试。
     *
     * @param e       请求异常
     * @param attempt 当前HTTP尝试序号（从1开始）
     * @param budget  本次逻辑请求的重试预算
     * @return true表示仍可继续下一次HTTP尝试
     */
    private boolean handleTransientException(Exception e, int attempt, RequestBudget budget) {
        budget.recordFailure(e);
        log.warn("第{}次请求Torn API出错, httpAttemptCount={}, elapsedMs={}",
                attempt, budget.httpAttemptCount(), budget.elapsedMillis(), e);
        return attempt != TornConstants.HTTP_ATTEMPT_COUNT && budget.pause();
    }

    /**
     * 将 RestClient 的 4xx/5xx 异常响应还原为响应实体，保留状态码、响应头与响应体。
     *
     * @param e RestClient 响应异常
     * @return 封装的响应实体
     */
    private ResponseEntity<String> toResponseEntity(RestClientResponseException e) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(e.getStatusCode());
        HttpHeaders headers = e.getResponseHeaders();
        if (headers != null) {
            builder.headers(headers);
        }
        return builder.body(e.getResponseBodyAsString());
    }

    /**
     * 处理响应并解析
     */
    private <T> ApiResponseResult<T> processResponse(TornApiRequestContext context, Class<T> responseType,
                                                     long factionId, RequestBudget budget) {
        ResponseEntity<String> response = context.response();
        if (budget.isPermitDenied()) {
            return ApiResponseResult.stop();
        }
        if (response == null) {
            return ApiResponseResult.retry();
        }
        if (context.hasError()) {
            return handleApiError(context, factionId != 0L, budget);
        }
        if (response.getStatusCode().isError()) {
            return resolveHttpErrorAction(context, budget, false);
        }
        String body = context.body();
        if (body == null || body.isEmpty()) {
            return ApiResponseResult.retry();
        }
        return ApiResponseResult.success(JsonUtils.jsonToObj(body, responseType));
    }

    /**
     * 统一处理 API 错误：先按 Torn 错误码分类，其余按 HTTP 状态码兜底。
     */
    private <T> ApiResponseResult<T> handleApiError(TornApiRequestContext context, boolean factionRequest,
                                                    RequestBudget budget) {
        Integer errorCode = context.getErrorCode();
        if (errorCode == null) {
            return resolveHttpErrorAction(context, budget, false);
        }
        TornApiErrorCodeEnum apiError = TornApiErrorCodeEnum.fromCode(errorCode);
        if (apiError == TornApiErrorCodeEnum.ID_ENTITY_RELATION_ERROR) {
            return handleIdEntityRelationError(context, factionRequest);
        }
        if (isInvalidKeyError(apiError)) {
            rejectInvalidKey(context, apiError);
        }
        if (apiError == TornApiErrorCodeEnum.TOO_MANY_REQUESTS) {
            return handleRateLimited(context, budget);
        }
        return resolveHttpErrorAction(context, budget, true);
    }

    /**
     * 判断错误码是否属于必须作废Key的Key失效类错误。
     */
    private boolean isInvalidKeyError(TornApiErrorCodeEnum apiError) {
        return apiError == TornApiErrorCodeEnum.INVALID_KEY
                || apiError == TornApiErrorCodeEnum.KEY_OWNER_FJ
                || apiError == TornApiErrorCodeEnum.KEY_OWNER_INACTIVE
                || apiError == TornApiErrorCodeEnum.KEY_PAUSED;
    }

    /**
     * 记录Key失效日志并抛出统一的无效Key业务异常；不依赖apiKey上下文，调用方未指定Key时同样适用。
     */
    private void rejectInvalidKey(TornApiRequestContext context, TornApiErrorCodeEnum apiError) {
        log.warn("Torn API Key错误 [HTTP状态码:{}, 错误码:{}], uri: {}, Key ID: {}",
                context.statusCode(), apiError.getCode(), context.uri(), context.keyId());
        throw new BizException(BotConstants.EX_INVALID_KEY, apiError.getMessage());
    }

    /**
     * 处理 ID 与实体关系不符错误：帮派请求且有关联Key时移出当前帮派池，随后立即终止。
     */
    private <T> ApiResponseResult<T> handleIdEntityRelationError(TornApiRequestContext context,
                                                                 boolean factionRequest) {
        if (factionRequest && context.apiKey() != null) {
            apiKeyConfig.removeFromFactionPool(context.apiKey());
            log.info("Torn API请求的ID与实体关系不符，已将Key移出当前帮派池，结束本次请求"
                            + " [HTTP状态码:{}, 错误码:{}], uri: {}, Key ID: {}",
                    context.statusCode(), context.getErrorCode(), context.uri(), context.keyId());
        } else {
            log.info("Torn API请求的ID与实体关系不符，结束本次请求 [HTTP状态码:{}, 错误码:{}], uri: {}",
                    context.statusCode(), context.getErrorCode(), context.uri());
        }
        return ApiResponseResult.stop();
    }

    /**
     * 处理限流：仅有关联Key且本机近60秒请求未达高压阈值时触发安全告警，
     * 按 Retry-After（无头时默认退避）且不超过剩余预算等待后重试。
     */
    private <T> ApiResponseResult<T> handleRateLimited(TornApiRequestContext context, RequestBudget budget) {
        if (context.apiKey() != null) {
            handleRateLimitedWithKey(context);
        } else {
            log.warn("Torn API触发限流但未关联具体Key，跳过安全告警 [HTTP状态码:{}, 错误码:{}], uri: {}",
                    context.statusCode(), context.getErrorCode(), context.uri());
        }
        long backoffMillis = parseRetryAfterMillis(context.response().getHeaders(), budget.remainingMillis());
        log.warn("Torn API触发限流，退避{}ms后重试 [HTTP状态码:{}, 错误码:{}], uri: {}, Key ID: {}",
                backoffMillis, context.statusCode(), context.getErrorCode(), context.uri(), context.keyId());
        budget.pause(backoffMillis);
        return ApiResponseResult.retry();
    }

    /**
     * 判断限流是否由本机近期高压引起：本机 IP 或该 Key 近60秒使用量达阈值时跳过Key泄露告警。
     *
     * @param context 请求上下文，调用方保证已关联具体Key
     */
    private void handleRateLimitedWithKey(TornApiRequestContext context) {
        TornApiKeyDO apiKey = context.apiKey();
        String keyIdentifier = TornApiRateLimiter.resolveKeyIdentifier(
                apiKey.getUserId(), apiKey.getId(), apiKey.getApiKey());
        int ipUsage = rateLimiter.getRecentIpUsage();
        int keyUsage = rateLimiter.getRecentKeyUsage(keyIdentifier);
        if (ipUsage >= TornConstants.API_RATE_LIMIT_IP_NOTICE_THRESHOLD
                || keyUsage >= TornConstants.API_RATE_LIMIT_KEY_NOTICE_THRESHOLD) {
            log.warn("Torn API触发限流，本机近期请求已达阈值，判定为本地限流并跳过Key泄露告警"
                            + " [HTTP状态码:{}, 错误码:{}], uri: {}, Key ID: {}, ipUsage={}, keyUsage={}",
                    context.statusCode(), context.getErrorCode(), context.uri(), context.keyId(), ipUsage, keyUsage);
            return;
        }
        apiKeySecurityNoticeManager.noticeApiKeySecurity(apiKey, context.uri());
    }

    /**
     * 解析 Retry-After 响应头（纯秒数）；缺失、非法或负数时使用默认退避，并按剩余预算上限截断。
     *
     * @param headers   响应头
     * @param maxMillis 允许的最大退避时长（剩余预算）
     * @return 退避毫秒数，位于 [0, max(0, maxMillis)] 区间
     */
    private long parseRetryAfterMillis(HttpHeaders headers, long maxMillis) {
        long boundedMax = Math.max(0L, maxMillis);
        long fallback = Math.min(TornConstants.HTTP_RATE_LIMIT_BACKOFF_MS, boundedMax);
        if (headers == null) {
            return fallback;
        }
        String retryAfter = headers.getFirst(TornConstants.HTTP_HEADER_RETRY_AFTER);
        if (retryAfter == null || retryAfter.isBlank()) {
            return fallback;
        }
        long seconds;
        try {
            seconds = Long.parseLong(retryAfter.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
        if (seconds < 0L) {
            return fallback;
        }
        if (seconds > Long.MAX_VALUE / 1000L) {
            return boundedMax;
        }
        return Math.min(seconds * 1000L, boundedMax);
    }

    /**
     * 非特定错误码（无 error 节点、error 无 code 或未枚举 code）按 HTTP 状态码分类：
     * 429 限流重试；5xx 预算内重试；其他 4xx 记录日志后立即终止；2xx 兼容旧逻辑重试。
     *
     * @param context      请求上下文
     * @param budget       本次逻辑请求的重试预算
     * @param hasErrorCode 响应是否带有可解析的 Torn error.code
     * @return 重试或终止结果
     */
    private <T> ApiResponseResult<T> resolveHttpErrorAction(TornApiRequestContext context, RequestBudget budget,
                                                            boolean hasErrorCode) {
        int statusCode = context.statusCode();
        if (statusCode == HttpStatus.TOO_MANY_REQUESTS.value()) {
            return handleRateLimited(context, budget);
        }
        if (context.response().getStatusCode().is5xxServerError()) {
            log.warn("Torn API服务端错误，将在预算内重试 [HTTP状态码:{}, 错误码:{}], uri: {}, Key ID: {}, response: {}",
                    statusCode, context.getErrorCode(), context.uri(), context.keyId(), context.body());
            return ApiResponseResult.retry();
        }
        if (context.response().getStatusCode().is4xxClientError()) {
            log.error("Torn API请求失败，终止本次请求 [HTTP状态码:{}, 错误码:{}], uri: {}, Key ID: {}, response: {}",
                    statusCode, context.getErrorCode(), context.uri(), context.keyId(), context.body());
            return ApiResponseResult.stop();
        }
        if (hasErrorCode) {
            log.error("Torn API报错 [错误码:{}], uri: {}, Key ID: {}, response: {}",
                    context.getErrorCode(), context.uri(), context.keyId(), context.body());
        } else {
            log.error("Torn API报错但无法解析错误码 [HTTP状态码:{}], uri: {}, Key ID: {}, response: {}",
                    statusCode, context.uri(), context.keyId(), context.body());
        }
        return ApiResponseResult.retry();
    }

    /**
     * 退避等待策略，测试可注入不真正阻塞的实现。
     */
    @FunctionalInterface
    interface BackoffSleeper {
        /**
         * 等待指定时长。
         *
         * @param millis 等待毫秒数
         * @throws InterruptedException 等待被中断时抛出
         */
        void sleep(long millis) throws InterruptedException;
    }

    /**
     * 单次逻辑请求的重试预算与尝试计数。
     * <p>
     * 预算自 {@code sendRequest} 入口开始计时，Key轮换与HTTP重试共用；预算耗尽后不再发起新尝试，
     * 因此在途尝试最多再多花一个响应读取超时。
     */
    private static final class RequestBudget {
        /**
         * 预算总时长（纳秒）
         */
        private static final long BUDGET_NANOS = Duration.ofMillis(TornConstants.HTTP_RETRY_BUDGET_MS).toNanos();
        private final BackoffSleeper sleeper;
        private final LongSupplier nanoClock;
        private final long startNanos;
        /**
         * 已排除的限流等待时长（纳秒），仅普通优先级累加
         */
        private long rateLimitWaitNanos;
        /**
         * 已完成的Key轮换次数
         */
        private int keyRotationCount;
        /**
         * 已发起的HTTP尝试次数
         */
        private int httpAttemptCount;
        /**
         * 最后一次失败原因
         */
        private Throwable lastCause;
        /**
         * 是否因限流等待失败放弃本次逻辑请求
         */
        private boolean permitDenied;

        private RequestBudget(BackoffSleeper sleeper, LongSupplier nanoClock) {
            this.sleeper = sleeper;
            this.nanoClock = nanoClock;
            this.startNanos = nanoClock.getAsLong();
        }

        /**
         * 已消耗的预算时长（纳秒），扣除普通优先级的限流排队等待且不为负。
         *
         * @return 已消耗预算纳秒数
         */
        private long usedNanos() {
            return Math.max(0L, nanoClock.getAsLong() - startNanos - rateLimitWaitNanos);
        }

        private boolean exhausted() {
            return permitDenied || usedNanos() >= BUDGET_NANOS;
        }

        private void markPermitDenied() {
            this.permitDenied = true;
        }

        private boolean isPermitDenied() {
            return permitDenied;
        }

        private void excludeRateLimitWait(long waitNanos) {
            rateLimitWaitNanos += Math.max(0L, waitNanos);
        }

        private long elapsedMillis() {
            return Duration.ofNanos(usedNanos()).toMillis();
        }

        /**
         * 剩余预算时长（毫秒），不低于0。
         *
         * @return 剩余预算毫秒数
         */
        private long remainingMillis() {
            long remainingNanos = BUDGET_NANOS - usedNanos();
            return Math.max(0L, Duration.ofNanos(remainingNanos).toMillis());
        }

        private void recordKeyRotation() {
            keyRotationCount++;
        }

        private void recordHttpAttempt() {
            httpAttemptCount++;
        }

        private void recordFailure(Throwable cause) {
            this.lastCause = cause;
        }

        private int keyRotationCount() {
            return keyRotationCount;
        }

        private int httpAttemptCount() {
            return httpAttemptCount;
        }

        private String lastCauseName() {
            return lastCause == null ? "NONE" : lastCause.getClass().getSimpleName();
        }

        /**
         * 使用默认退避时长重试前等待。
         *
         * @return true表示退避后仍有预算可继续重试
         */
        private boolean pause() {
            return pause(TornConstants.HTTP_RETRY_BACKOFF_MS);
        }

        /**
         * 重试前退避；退避时长按剩余预算上限截断，退避后仍超预算则返回false，调用方必须放弃本次逻辑请求。
         *
         * @param requestedMillis 期望退避时长（毫秒）
         * @return true表示退避后仍有预算可继续重试
         */
        private boolean pause(long requestedMillis) {
            long remaining = remainingMillis();
            if (remaining <= 0L) {
                return false;
            }
            long delayMillis = Math.clamp(requestedMillis, 0L, remaining);
            try {
                sleeper.sleep(delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            return !exhausted();
        }
    }

    private record ApiResponseResult<T>(
            T result,
            boolean shouldRetry) {
        private static <T> ApiResponseResult<T> success(T result) {
            return new ApiResponseResult<>(result, result == null);
        }

        private static <T> ApiResponseResult<T> stop() {
            return new ApiResponseResult<>(null, false);
        }

        private static <T> ApiResponseResult<T> retry() {
            return new ApiResponseResult<>(null, true);
        }
    }
}
