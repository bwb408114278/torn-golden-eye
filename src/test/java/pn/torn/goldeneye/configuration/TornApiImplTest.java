package pn.torn.goldeneye.configuration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.*;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import pn.torn.goldeneye.base.exception.BizException;
import pn.torn.goldeneye.base.torn.TornReqParam;
import pn.torn.goldeneye.base.torn.TornReqParamV2;
import pn.torn.goldeneye.configuration.ratelimit.TornApiRateLimiter;
import pn.torn.goldeneye.configuration.ratelimit.TornApiRequestPriority;
import pn.torn.goldeneye.constants.bot.BotConstants;
import pn.torn.goldeneye.constants.torn.TornConstants;
import pn.torn.goldeneye.repository.model.setting.TornApiKeyDO;
import pn.torn.goldeneye.torn.manager.torn.TornApiKeySecurityNoticeManager;
import pn.torn.goldeneye.torn.model.key.TornApiKeyDTO;
import pn.torn.goldeneye.torn.model.torn.stocks.TornStocksDTO;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Torn API HTTP状态码适配与Key为空保护测试
 * <p>
 * 通过本地桩请求工厂驱动真实 RestClient 状态处理与重试/作废链路，不发起任何外网请求；
 * 退避等待策略注入为记录时长的桩实现，避免单测真实睡眠导致耗时膨胀。
 *
 * @author Bai
 * @version 1.10.1
 * @since 2026.12.29
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Torn API HTTP状态码适配与Key为空保护测试")
class TornApiImplTest {
    private static final long FACTION_ID = 20465L;

    @Mock
    private TornApiKeyConfig apiKeyConfig;

    @Mock
    private TornApiKeySecurityNoticeManager securityNoticeManager;

    private StubRequestFactory requestFactory;
    private List<Long> sleepRequests;
    private TornApiImpl tornApi;

    @BeforeEach
    void setUp() {
        requestFactory = new StubRequestFactory();
        sleepRequests = new ArrayList<>();
        tornApi = new TornApiImpl(apiKeyConfig, securityNoticeManager, requestFactory, sleepRequests::add,
                new TornApiRateLimiter());
    }

    @Test
    @DisplayName("v2请求携带X-Http-Status-Codes与Authorization请求头")
    void sendRequest_v2Request_sendsHttpStatusCodesAndAuthorizationHeaders() {
        enqueueJson(HttpStatus.OK, "{\"status\":\"ok\"}");
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        Map<?, ?> result = tornApi.sendRequest(new TestParam(false), Map.class);

        assertEquals("ok", result.get("status"));
        RecordedRequest request = requestFactory.requests().getFirst();
        assertEquals("true", request.headers().getFirst(TornConstants.HTTP_HEADER_X_HTTP_STATUS_CODES));
        assertEquals("ApiKey test-key-1", request.headers().getFirst(HttpHeaders.AUTHORIZATION));
    }

    @Test
    @DisplayName("v1请求不携带X-Http-Status-Codes请求头")
    void sendRequest_v1Request_doesNotSendHttpStatusCodesHeader() {
        enqueueJson(HttpStatus.OK, "{\"status\":\"ok\"}");
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        Map<?, ?> result = tornApi.sendRequest(new TestV1Param(), Map.class);

        assertEquals("ok", result.get("status"));
        RecordedRequest request = requestFactory.requests().getFirst();
        assertNull(request.headers().getFirst(TornConstants.HTTP_HEADER_X_HTTP_STATUS_CODES));
    }

    @Test
    @DisplayName("HTTP 200兼容错误码2_作废Key并抛出无效Key业务异常")
    void sendRequest_http200ErrorCode2_invalidatesKeyAndThrowsInvalidKey() {
        enqueueJson(HttpStatus.OK, "{\"error\":{\"code\":2,\"error\":\"Invalid API key\"}}");
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        TestParam param = new TestParam(false);
        BizException exception = assertThrows(BizException.class,
                () -> tornApi.sendRequest(param, Map.class));

        assertEquals(BotConstants.EX_INVALID_KEY, exception.getCode());
        verify(apiKeyConfig).invalidateKey(key);
        assertEquals(1, requestFactory.requests().size());
    }

    @Test
    @DisplayName("HTTP 401错误码2_作废Key并抛出无效Key业务异常")
    void sendRequest_http401ErrorCode2_invalidatesKeyAndThrowsInvalidKey() {
        enqueueJson(HttpStatus.UNAUTHORIZED, "{\"error\":{\"code\":2,\"error\":\"Invalid API key\"}}");
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        TestParam param = new TestParam(false);
        BizException exception = assertThrows(BizException.class,
                () -> tornApi.sendRequest(param, Map.class));

        assertEquals(BotConstants.EX_INVALID_KEY, exception.getCode());
        verify(apiKeyConfig).invalidateKey(key);
        assertEquals(1, requestFactory.requests().size());
    }

    @ParameterizedTest
    @ValueSource(ints = {18, 10, 13})
    @DisplayName("HTTP 403错误码18或10或13_作废Key并抛出无效Key业务异常")
    void sendRequest_http403InvalidKeyCodes_invalidatesKeyAndThrowsInvalidKey(int errorCode) {
        enqueueJson(HttpStatus.FORBIDDEN,
                "{\"error\":{\"code\":" + errorCode + ",\"error\":\"API key unavailable\"}}");
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        TestParam param = new TestParam(false);
        BizException exception = assertThrows(BizException.class,
                () -> tornApi.sendRequest(param, Map.class));

        assertEquals(BotConstants.EX_INVALID_KEY, exception.getCode());
        verify(apiKeyConfig).invalidateKey(key);
        assertEquals(1, requestFactory.requests().size());
    }

    @Test
    @DisplayName("帮派请求HTTP 403错误码7_移出帮派池且立即停止不再重试")
    void sendRequest_http403IdEntityRelationError_removesFromFactionPoolAndStops() {
        enqueueJson(HttpStatus.FORBIDDEN,
                "{\"error\":{\"code\":7,\"error\":\"Incorrect ID-entity relation\"}}");
        TornApiKeyDO key = buildKey(2L);
        when(apiKeyConfig.getFactionKey(FACTION_ID, true)).thenReturn(key);

        Map<?, ?> result = tornApi.sendRequest(FACTION_ID, new TestParam(true), Map.class);

        assertNull(result);
        assertEquals(1, requestFactory.requests().size());
        verify(apiKeyConfig, times(1)).getFactionKey(FACTION_ID, true);
        verify(apiKeyConfig).removeFromFactionPool(key);
        assertTrue(sleepRequests.isEmpty(), "错误码7应立即停止, 不得触发任何退避");
    }

    @ParameterizedTest
    @CsvSource({
            "400, 4",
            "404, 6",
            "403, 16"
    })
    @DisplayName("永久性4xx_仅请求一次即停止返回null且不轮换Key")
    void sendRequest_permanentClientError_stopsAfterSingleAttempt(int httpStatus, int errorCode) {
        enqueueJson(HttpStatusCode.valueOf(httpStatus),
                "{\"error\":{\"code\":" + errorCode + ",\"error\":\"client error\"}}");
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        Map<?, ?> result = tornApi.sendRequest(new TestParam(false), Map.class);

        assertNull(result);
        assertEquals(1, requestFactory.requests().size());
        verify(apiKeyConfig, times(1)).getEnableKey();
        verify(apiKeyConfig, never()).invalidateKey(any());
        assertTrue(sleepRequests.isEmpty(), "永久性4xx不得触发同Key重试或Key轮换退避");
    }

    @Test
    @DisplayName("HTTP 429错误码5_触发限流告警并按Retry-After退避后重试成功")
    void sendRequest_http429RateLimited_noticesSecurityAndRetriesAfterBackoff() {
        requestFactory.enqueue(HttpStatus.TOO_MANY_REQUESTS,
                "{\"error\":{\"code\":5,\"error\":\"Too many requests\"}}", jsonHeaders("1"));
        enqueueJson(HttpStatus.OK, "{\"status\":\"ok\"}");
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        Map<?, ?> result = tornApi.sendRequest(new TestParam(false), Map.class);

        assertEquals("ok", result.get("status"));
        assertEquals(2, requestFactory.requests().size());
        verify(securityNoticeManager).noticeApiKeySecurity(key, "/faction/1/basic");
        assertEquals(List.of(1_000L, TornConstants.HTTP_RETRY_BACKOFF_MS), sleepRequests);
        assertTrue(sleepRequests.stream().allMatch(ms -> ms <= TornConstants.HTTP_RETRY_BUDGET_MS));
    }

    @Test
    @DisplayName("HTTP 429且Retry-After超过预算_退避时长截断到预算上限")
    void sendRequest_http429RetryAfterExceedsBudget_truncatesBackoffToBudget() {
        requestFactory.enqueue(HttpStatus.TOO_MANY_REQUESTS,
                "{\"error\":{\"code\":5,\"error\":\"Too many requests\"}}", jsonHeaders("60"));
        enqueueJson(HttpStatus.OK, "{\"status\":\"ok\"}");
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        Map<?, ?> result = tornApi.sendRequest(new TestParam(false), Map.class);

        assertEquals("ok", result.get("status"));
        long firstSleep = sleepRequests.getFirst();
        assertTrue(firstSleep <= TornConstants.HTTP_RETRY_BUDGET_MS, "退避不得超出总预算");
        assertTrue(firstSleep > 20_000L, "60s的Retry-After应被截断到剩余预算上限附近而非原值");
    }

    @Test
    @DisplayName("HTTP 503返回非JSON的HTML报文_不抛解析异常且按预算重试直到耗尽")
    void sendRequest_http503HtmlBody_retriesWithinBudgetWithoutJsonError() {
        String htmlBody = "<!DOCTYPE html><html><body>503 Service Unavailable</body></html>";
        HttpHeaders htmlHeaders = new HttpHeaders();
        htmlHeaders.setContentType(MediaType.TEXT_HTML);
        for (int i = 0; i < 4; i++) {
            requestFactory.enqueue(HttpStatus.SERVICE_UNAVAILABLE, htmlBody, htmlHeaders);
        }
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        Map<?, ?> result = tornApi.sendRequest(new TestParam(false), Map.class);

        assertNull(result);
        assertEquals(4, requestFactory.requests().size(), "每轮Key最多2次HTTP尝试, 共2轮Key轮换");
        verify(apiKeyConfig, times(2)).getEnableKey();
        verify(securityNoticeManager, never()).noticeApiKeySecurity(any(), any());
        assertTrue(sleepRequests.stream().allMatch(ms -> ms == TornConstants.HTTP_RETRY_BACKOFF_MS));
    }

    @Test
    @DisplayName("key/info传入apiKey为null且HTTP 401错误码2_不抛NPE而是抛出无效Key业务异常")
    void sendRequest_keyInfoWithNullApiKeyHttp401ErrorCode2_throwsInvalidKeyBizException() {
        enqueueJson(HttpStatus.UNAUTHORIZED, "{\"error\":{\"code\":2,\"error\":\"Invalid API key\"}}");

        TornApiKeyDTO param = new TornApiKeyDTO("bad-key");
        BizException exception = assertThrows(BizException.class,
                () -> tornApi.sendRequest(param, null, Map.class));

        assertEquals(BotConstants.EX_INVALID_KEY, exception.getCode());
        assertEquals(1, requestFactory.requests().size());
        RecordedRequest request = requestFactory.requests().getFirst();
        assertNull(request.headers().getFirst(HttpHeaders.AUTHORIZATION), "未指定Key时不得发送Authorization请求头");
        verify(apiKeyConfig, never()).invalidateKey(any());
        verify(securityNoticeManager, never()).noticeApiKeySecurity(any(), any());
    }

    @Test
    @DisplayName("key/info传入apiKey为null且HTTP 429错误码5_跳过安全告警且不抛NPE")
    void sendRequest_keyInfoWithNullApiKeyHttp429ErrorCode5_skipsSecurityNoticeWithoutNpe() {
        requestFactory.enqueue(HttpStatus.TOO_MANY_REQUESTS,
                "{\"error\":{\"code\":5,\"error\":\"Too many requests\"}}", jsonHeaders("1"));

        Map<?, ?> result = tornApi.sendRequest(new TornApiKeyDTO("bad-key"), null, Map.class);

        assertNull(result);
        assertEquals(1, requestFactory.requests().size());
        verify(securityNoticeManager, never()).noticeApiKeySecurity(any(), any());
        assertEquals(List.of(1_000L), sleepRequests);
    }

    @Test
    @DisplayName("普通优先级等待限流窗口超过25秒_排除等待耗时并成功返回结果")
    void sendRequest_normalPriorityWaitExceedsBudget_excludesWaitAndSucceeds() {
        AtomicLong clock = new AtomicLong();
        TornApiRateLimiter limiter = new TornApiRateLimiter(clock::get, clock::addAndGet);
        for (int i = 0; i < TornConstants.API_RATE_LIMIT_IP_NORMAL_MAX; i++) {
            assertTrue(limiter.acquire(null, TornApiRequestPriority.NORMAL, 0L));
        }
        long waitMillis = 35_000L;
        clock.set(TimeUnit.MILLISECONDS.toNanos(TornConstants.API_RATE_LIMIT_WINDOW_MS - waitMillis));
        tornApi = new TornApiImpl(apiKeyConfig, securityNoticeManager, requestFactory, sleepRequests::add,
                limiter, clock::get);
        enqueueJson(HttpStatus.OK, "{\"status\":\"ok\"}");
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        Map<?, ?> result = tornApi.sendRequest(new TestParam(false), Map.class);

        assertEquals("ok", result.get("status"));
        assertEquals(1, requestFactory.requests().size());
        assertEquals(TimeUnit.MILLISECONDS.toNanos(TornConstants.API_RATE_LIMIT_WINDOW_MS), clock.get(),
                "限流排队35秒后窗口滑出并成功获取配额");
        verify(apiKeyConfig).returnKey(key);
        assertTrue(sleepRequests.isEmpty(), "限流等待由限流器完成, 不产生重试退避");
    }

    @Test
    @DisplayName("高优先级限流等待超过25秒预算_放弃请求且不触发Key轮换")
    void sendRequest_highPriorityRateLimitWaitExceedsBudget_stopsWithoutKeyRotation() {
        AtomicLong clock = new AtomicLong();
        TornApiRateLimiter limiter = new TornApiRateLimiter(clock::get, clock::addAndGet);
        for (int i = 0; i < TornConstants.API_RATE_LIMIT_IP_MAX; i++) {
            assertTrue(limiter.acquire(null, TornApiRequestPriority.HIGH, 0L));
        }
        tornApi = new TornApiImpl(apiKeyConfig, securityNoticeManager, requestFactory, sleepRequests::add,
                limiter, clock::get);
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        Map<?, ?> result = tornApi.sendRequest(new TornStocksDTO(), Map.class);

        assertNull(result);
        assertTrue(requestFactory.requests().isEmpty(), "预算耗尽时不得外发HTTP请求");
        assertEquals(TimeUnit.MILLISECONDS.toNanos(TornConstants.HTTP_RETRY_BUDGET_MS), clock.get(),
                "HIGH等待上限应为25秒预算");
        verify(apiKeyConfig, times(1)).getEnableKey();
        verify(apiKeyConfig).returnKey(key);
        assertTrue(sleepRequests.isEmpty(), "permitDenied 应直接停止, 不得触发Key轮换重试退避");
        verify(securityNoticeManager, never()).noticeApiKeySecurity(any(), any());
    }

    @Test
    @DisplayName("普通IP配额打满后_股票请求以HIGH优先级使用预留配额并通过")
    void sendRequest_stocksDtoHighPriority_usesReservedQuotaAndSucceeds() {
        AtomicLong clock = new AtomicLong();
        TornApiRateLimiter limiter = new TornApiRateLimiter(clock::get, clock::addAndGet);
        for (int i = 0; i < TornConstants.API_RATE_LIMIT_IP_NORMAL_MAX; i++) {
            assertTrue(limiter.acquire(null, TornApiRequestPriority.NORMAL, 0L));
        }
        tornApi = new TornApiImpl(apiKeyConfig, securityNoticeManager, requestFactory, sleepRequests::add, limiter);
        enqueueJson(HttpStatus.OK, "{\"status\":\"ok\"}");
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        Map<?, ?> result = tornApi.sendRequest(new TornStocksDTO(), Map.class);

        assertEquals("ok", result.get("status"));
        assertEquals(1, requestFactory.requests().size());
        assertEquals(801, limiter.getRecentIpUsage());
    }

    @Test
    @DisplayName("本机IP达到告警阈值时收到错误码5_跳过Key泄露告警并重试成功")
    void sendRequest_rateLimitedWhenIpNearThreshold_skipsSecurityNotice() {
        AtomicLong clock = new AtomicLong();
        TornApiRateLimiter limiter = new TornApiRateLimiter(clock::get, clock::addAndGet);
        for (int i = 0; i < TornConstants.API_RATE_LIMIT_IP_NOTICE_THRESHOLD - 1; i++) {
            assertTrue(limiter.acquire(null, TornApiRequestPriority.NORMAL, 0L));
        }
        tornApi = new TornApiImpl(apiKeyConfig, securityNoticeManager, requestFactory, sleepRequests::add, limiter);
        requestFactory.enqueue(HttpStatus.TOO_MANY_REQUESTS,
                "{\"error\":{\"code\":5,\"error\":\"Too many requests\"}}", jsonHeaders("1"));
        enqueueJson(HttpStatus.OK, "{\"status\":\"ok\"}");
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        Map<?, ?> result = tornApi.sendRequest(new TestParam(false), Map.class);

        assertEquals("ok", result.get("status"));
        assertEquals(2, requestFactory.requests().size());
        verify(securityNoticeManager, never()).noticeApiKeySecurity(any(), any());
    }

    @Test
    @DisplayName("本机单Key达到告警阈值时收到错误码5_跳过Key泄露告警并重试成功")
    void sendRequest_rateLimitedWhenKeyNearThreshold_skipsSecurityNotice() {
        AtomicLong clock = new AtomicLong();
        TornApiRateLimiter limiter = new TornApiRateLimiter(clock::get, clock::addAndGet);
        for (int i = 0; i < TornConstants.API_RATE_LIMIT_KEY_NOTICE_THRESHOLD - 1; i++) {
            assertTrue(limiter.acquire("u:1000", TornApiRequestPriority.NORMAL, 0L));
        }
        tornApi = new TornApiImpl(apiKeyConfig, securityNoticeManager, requestFactory, sleepRequests::add, limiter);
        requestFactory.enqueue(HttpStatus.TOO_MANY_REQUESTS,
                "{\"error\":{\"code\":5,\"error\":\"Too many requests\"}}", jsonHeaders("1"));
        enqueueJson(HttpStatus.OK, "{\"status\":\"ok\"}");
        TornApiKeyDO key = buildKey(1L);
        when(apiKeyConfig.getEnableKey()).thenReturn(key);

        Map<?, ?> result = tornApi.sendRequest(new TestParam(false), Map.class);

        assertEquals("ok", result.get("status"));
        assertEquals(2, requestFactory.requests().size());
        verify(securityNoticeManager, never()).noticeApiKeySecurity(any(), any());
    }

    private void enqueueJson(HttpStatusCode status, String body) {
        HttpHeaders headers = jsonHeaders(null);
        requestFactory.enqueue(status, body, headers);
    }

    private HttpHeaders jsonHeaders(String retryAfter) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (retryAfter != null) {
            headers.set(TornConstants.HTTP_HEADER_RETRY_AFTER, retryAfter);
        }
        return headers;
    }

    private TornApiKeyDO buildKey(long id) {
        TornApiKeyDO keyDO = new TornApiKeyDO();
        keyDO.setId(id);
        keyDO.setUserId(id * 1000L);
        keyDO.setFactionId(FACTION_ID);
        keyDO.setApiKey("test-key-" + id);
        keyDO.setUseCount(0);
        keyDO.setHasFactionAccess(true);
        return keyDO;
    }

    private static final class TestParam implements TornReqParamV2 {
        private final boolean needFactionAccess;

        private TestParam(boolean needFactionAccess) {
            this.needFactionAccess = needFactionAccess;
        }

        @Override
        public String uri() {
            return "/faction/1/basic";
        }

        @Override
        public boolean needFactionAccess() {
            return needFactionAccess;
        }

        @Override
        public MultiValueMap<String, String> buildReqParam() {
            return new LinkedMultiValueMap<>();
        }
    }

    private static final class TestV1Param implements TornReqParam {
        @Override
        public String uri() {
            return "/faction";
        }

        @Override
        public Long getId() {
            return 1L;
        }

        @Override
        public String getSection() {
            return "basic";
        }
    }

    private record RecordedRequest(HttpMethod method, URI uri, HttpHeaders headers) {
    }

    private record StubResponse(HttpStatusCode status, String body, HttpHeaders headers) {
    }

    private static final class StubRequestFactory implements ClientHttpRequestFactory {
        private final Deque<StubResponse> responseQueue = new ArrayDeque<>();
        private final List<RecordedRequest> recordedRequests = new ArrayList<>();

        private void enqueue(HttpStatusCode status, String body, HttpHeaders headers) {
            responseQueue.add(new StubResponse(status, body, headers));
        }

        private List<RecordedRequest> requests() {
            return recordedRequests;
        }

        @Override
        public ClientHttpRequest createRequest(URI uri, HttpMethod httpMethod) {
            return new StubClientHttpRequest(this, uri, httpMethod);
        }
    }

    private static final class StubClientHttpRequest implements ClientHttpRequest {
        private final StubRequestFactory factory;
        private final URI uri;
        private final HttpMethod method;
        private final HttpHeaders headers = new HttpHeaders();
        private final Map<String, Object> attributes = new HashMap<>();

        private StubClientHttpRequest(StubRequestFactory factory, URI uri, HttpMethod method) {
            this.factory = factory;
            this.uri = uri;
            this.method = method;
        }

        @Override
        public HttpMethod getMethod() {
            return method;
        }

        @Override
        public URI getURI() {
            return uri;
        }

        @Override
        public Map<String, Object> getAttributes() {
            return attributes;
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }

        @Override
        public OutputStream getBody() {
            return OutputStream.nullOutputStream();
        }

        @Override
        public ClientHttpResponse execute() throws IOException {
            HttpHeaders headersCopy = new HttpHeaders();
            headersCopy.putAll(headers);
            factory.recordedRequests.add(new RecordedRequest(method, uri, headersCopy));
            StubResponse stub = factory.responseQueue.poll();
            if (stub == null) {
                throw new IOException("未配置桩响应: " + method + " " + uri);
            }
            return new StubClientHttpResponse(stub);
        }
    }

    private static final class StubClientHttpResponse implements ClientHttpResponse {
        private final StubResponse stub;

        private StubClientHttpResponse(StubResponse stub) {
            this.stub = stub;
        }

        @Override
        public HttpStatusCode getStatusCode() {
            return stub.status();
        }

        @Override
        public String getStatusText() {
            return String.valueOf(stub.status().value());
        }

        @Override
        public HttpHeaders getHeaders() {
            return stub.headers();
        }

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(stub.body().getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public void close() {
            // Keep empty
        }
    }
}
