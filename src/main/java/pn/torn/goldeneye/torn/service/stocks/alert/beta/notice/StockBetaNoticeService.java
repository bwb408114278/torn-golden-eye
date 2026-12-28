package pn.torn.goldeneye.torn.service.stocks.alert.beta.notice;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockNoticeStatusEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockNoticeTypeEnum;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockNoticeAuditDAO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockNoticeAuditDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.config.StockBetaRuleDefinition;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.execution.BetaExecutionResult;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.execution.BetaExecutionResult.ResultType;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.subscription.StockBetaSubscriptionService;
import pn.torn.goldeneye.torn.service.stocks.alert.market.StockMarketClock;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.StockNoticeNoGenerator;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.StockNoticePayloadCanonicalizer;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.mention.StockNoticeDeliverySnapshot;
import pn.torn.goldeneye.torn.service.stocks.alert.portfolio.StockPortfolioService;
import pn.torn.goldeneye.utils.JsonUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * β策略通知审计服务 - β建仓/β换仓/α退役切流公告审计写入与首次冻结的唯一宿主。
 * <p>
 * 触发语义: 仅当β执行结果已真实落地({@link BetaExecutionResult#executed()})时写一条
 * {@link StockNoticeStatusEnum#PENDING}自包含审计行;决策失败或本轮到点无决策不写通知。
 * <ul>
 *   <li>{@code INITIAL_ENTRY} → {@code BETA_ENTRY}, batchId为新仓批次ID;</li>
 *   <li>{@code REBALANCE} → {@code BETA_REBALANCE}, batchId为新仓批次ID, payload另固化closedBatchId;</li>
 *   <li>{@code CUTOVER} → {@code BETA_CUTOVER}, batchId为null(正文自包含,幂等键为summaryDate+类型),
 *       payload固化被退役VIP_ALPHA正式仓ID(忽略影子仓)与同股标记。</li>
 * </ul>
 * <p>
 * 幂等防重: 写入前先按业务唯一键回读既有行,已存在则跳过,避免轮次重试或进程恢复重复写入;
 * 数据库部分唯一索引({@code uk_stock_notice_audit_batch_type}与
 * {@code uk_stock_notice_audit_beta_cutover})继续兜底并发场景。
 * <p>
 * 冻结口径: 创建时即查询当日有效β订阅名单并归一化,与最终正文一并写入
 * {@code messageText/atQqIds/frozenAt}并计算payloadHash;后续自动重发只复用该冻结快照,
 * 成员在首次冻结后退订不会改变已冻结的@名单。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockBetaNoticeService {
    /**
     * β通知编号前缀(与批次N、日报D、年报A、继续持有H区分)。
     */
    private static final String NOTICE_NO_PREFIX = "B";

    private final TornStockNoticeAuditDAO noticeAuditDao;
    private final ProjectProperty projectProperty;
    private final StockMarketClock marketClock;
    private final StockBetaSubscriptionService subscriptionService;

    /**
     * 记录一次β执行产生的通知审计行(PENDING)并立即冻结最终正文与@名单。
     * <p>
     * 非执行成功结果(null、NONE、FAILED)直接忽略;同业务唯一键已存在时只记录日志并跳过。
     * 通知在轮次事务内写入、事务提交后才由发送链投递。
     *
     * @param result    β执行结果
     * @param roundTime 本轮执行桶起点
     */
    public void recordExecutionNotice(BetaExecutionResult result, LocalDateTime roundTime) {
        if (result == null || !result.executed()) {
            return;
        }
        Objects.requireNonNull(roundTime, "轮次时间不能为空");
        NoticeDraft draft = buildDraft(result, roundTime);
        if (alreadyRecorded(draft, roundTime)) {
            log.info("β策略通知-同类审计行已存在,幂等跳过: noticeType={}, batchId={}, roundTime={}",
                    draft.noticeType().getCode(), draft.batchId(), roundTime);
            return;
        }
        TornStockNoticeAuditDO notice = buildAudit(draft, roundTime);
        noticeAuditDao.save(notice);
        log.info("β策略通知审计写入完成: noticeType={}, batchId={}, summaryDate={}, noticeNo={}",
                notice.getNoticeType(), notice.getBatchId(), notice.getSummaryDate(), notice.getNoticeNo());
    }

    /**
     * 按执行结果类型选择通知类型与文案渲染模板。
     *
     * @param result    β执行结果(已确认为executed)
     * @param roundTime 本轮执行桶起点
     * @return 通知草稿
     */
    private NoticeDraft buildDraft(BetaExecutionResult result, LocalDateTime roundTime) {
        ResultType resultType = result.resultType();
        if (resultType == ResultType.INITIAL_ENTRY) {
            return buildEntryDraft(result, roundTime);
        }
        if (resultType == ResultType.REBALANCE) {
            return buildRebalanceDraft(result, roundTime);
        }
        if (resultType == ResultType.CUTOVER) {
            return buildCutoverDraft(result, roundTime);
        }
        throw new IllegalStateException("不支持的β执行结果类型: " + resultType);
    }

    /**
     * 构造β建仓通知草稿。
     *
     * @param result    β执行结果
     * @param roundTime 执行桶起点
     * @return 通知草稿
     */
    private NoticeDraft buildEntryDraft(BetaExecutionResult result, LocalDateTime roundTime) {
        TornStockVirtualBatchDO newBatch = Objects.requireNonNull(result.newBatch(), "β建仓新仓批次不能为空");
        String messageText = StockBetaNoticeRenderer.renderEntry(newBatch, roundTime);
        return new NoticeDraft(StockNoticeTypeEnum.BETA_ENTRY, newBatch.getId(), null, null,
                result.decisionId(), false, messageText);
    }

    /**
     * 构造β换仓通知草稿。
     *
     * @param result    β执行结果
     * @param roundTime 执行桶起点
     * @return 通知草稿
     */
    private NoticeDraft buildRebalanceDraft(BetaExecutionResult result, LocalDateTime roundTime) {
        TornStockVirtualBatchDO closedBatch = Objects.requireNonNull(result.closedBatch(), "β换仓原仓批次不能为空");
        TornStockVirtualBatchDO newBatch = Objects.requireNonNull(result.newBatch(), "β换仓新仓批次不能为空");
        String messageText = StockBetaNoticeRenderer.renderRebalance(closedBatch, newBatch, roundTime);
        return new NoticeDraft(StockNoticeTypeEnum.BETA_REBALANCE, newBatch.getId(), closedBatch.getId(), null,
                result.decisionId(), false, messageText);
    }

    /**
     * 构造α退役切换β公告草稿:只挑选VIP_ALPHA正式在途仓参与渲染,忽略影子退役批次。
     *
     * @param result    β执行结果
     * @param roundTime 执行桶起点
     * @return 通知草稿
     */
    private NoticeDraft buildCutoverDraft(BetaExecutionResult result, LocalDateTime roundTime) {
        TornStockVirtualBatchDO newBatch = Objects.requireNonNull(result.newBatch(), "β切流首单批次不能为空");
        TornStockVirtualBatchDO retiredAlphaBatch = findRetiredAlphaBatch(result.retiredBatches());
        String messageText = StockBetaNoticeRenderer.renderCutover(retiredAlphaBatch, newBatch, roundTime,
                result.sameStockAsRetiredAlpha());
        Long retiredAlphaBatchId = retiredAlphaBatch == null ? null : retiredAlphaBatch.getId();
        return new NoticeDraft(StockNoticeTypeEnum.BETA_CUTOVER, null, null, retiredAlphaBatchId,
                result.decisionId(), result.sameStockAsRetiredAlpha(), messageText);
    }

    /**
     * 从退役批次清单中挑选VIP_ALPHA正式在途仓,影子仓与其他组合批次一律忽略。
     *
     * @param retiredBatches 退役批次清单
     * @return VIP_ALPHA正式在途仓;不存在时返回null
     */
    private TornStockVirtualBatchDO findRetiredAlphaBatch(List<TornStockVirtualBatchDO> retiredBatches) {
        return retiredBatches.stream()
                .filter(Objects::nonNull)
                .filter(batch -> StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE.equals(batch.getPortfolioCode()))
                .findFirst()
                .orElse(null);
    }

    /**
     * 按业务唯一键判断同类审计行是否已存在。
     * <p>
     * BETA_CUTOVER按(summaryDate, BETA_CUTOVER);BETA_ENTRY/BETA_REBALANCE按(batchId, noticeType)。
     *
     * @param draft     通知草稿
     * @param roundTime 执行桶起点
     * @return 已存在返回true
     */
    private boolean alreadyRecorded(NoticeDraft draft, LocalDateTime roundTime) {
        if (draft.noticeType() == StockNoticeTypeEnum.BETA_CUTOVER) {
            return noticeAuditDao.selectBySummaryDateAndType(roundTime.toLocalDate(),
                    draft.noticeType().getCode()) != null;
        }
        return noticeAuditDao.selectByBatchIdAndType(draft.batchId(), draft.noticeType().getCode()) != null;
    }

    /**
     * 构造已冻结的PENDING通知审计行。
     *
     * @param draft     通知草稿
     * @param roundTime 执行桶起点
     * @return 未保存的通知审计DO
     */
    private TornStockNoticeAuditDO buildAudit(NoticeDraft draft, LocalDateTime roundTime) {
        LocalDateTime frozenAt = marketClock.now();
        List<Long> atQqIds = subscriptionService.listActiveSubscriberQqIds(roundTime.toLocalDate());
        StockNoticeDeliverySnapshot delivery = new StockNoticeDeliverySnapshot(draft.messageText(), atQqIds);
        String payloadSnapshot = StockNoticePayloadCanonicalizer.mergeAndCanonicalize(
                buildBusinessPayload(draft, roundTime), delivery, frozenAt);
        TornStockNoticeAuditDO notice = new TornStockNoticeAuditDO();
        notice.setNoticeNo(StockNoticeNoGenerator.generate(frozenAt, NOTICE_NO_PREFIX,
                "-" + draft.noticeType().getCode()));
        notice.setNoticeType(draft.noticeType().getCode());
        notice.setBatchId(draft.batchId());
        notice.setSummaryDate(roundTime.toLocalDate());
        notice.setGroupId(projectProperty.getVipGroupId());
        notice.setScheduledRoundTime(roundTime);
        notice.setSendStatus(StockNoticeStatusEnum.PENDING.getCode());
        notice.setSendAttemptCount(0);
        notice.setMessageRuleVersion(StockBetaRuleDefinition.MESSAGE_RULE_VERSION);
        notice.setPayloadSnapshot(payloadSnapshot);
        notice.setPayloadHash(StockNoticePayloadCanonicalizer.sha256(payloadSnapshot));
        return notice;
    }

    /**
     * 构造冻结前的业务payload(正文、@名单与冻结时间由canonicalizer合并写入)。
     *
     * @param draft     通知草稿
     * @param roundTime 执行桶起点
     * @return 业务payload JSON文本
     */
    private String buildBusinessPayload(NoticeDraft draft, LocalDateTime roundTime) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("noticeType", draft.noticeType().getCode());
        payload.put("portfolioCode", StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        payload.put("decisionId", draft.decisionId());
        payload.put("batchId", draft.batchId());
        payload.put("closedBatchId", draft.closedBatchId());
        payload.put("retiredAlphaBatchId", draft.retiredAlphaBatchId());
        payload.put("sameStockAsRetiredAlpha", draft.sameStockAsRetiredAlpha());
        payload.put("summaryDate", roundTime.toLocalDate().toString());
        payload.put("roundTime", roundTime.toString());
        payload.put("groupId", projectProperty.getVipGroupId());
        payload.put("messageRuleVersion", StockBetaRuleDefinition.MESSAGE_RULE_VERSION);
        return JsonUtils.objToJson(payload);
    }

    /**
     * β通知草稿: 承载通知类型、业务关联ID与已渲染的最终正文。
     *
     * @param noticeType              通知类型
     * @param batchId                 关联批次ID(BETA_CUTOVER为null)
     * @param closedBatchId           换出原仓批次ID(仅BETA_REBALANCE非空)
     * @param retiredAlphaBatchId     被退役α正式仓批次ID(仅BETA_CUTOVER且α有在途仓时非空)
     * @param decisionId              关联β决策ID
     * @param sameStockAsRetiredAlpha β目标股是否与被退役α正式仓同股
     * @param messageText             已渲染的最终正文
     */
    private record NoticeDraft(StockNoticeTypeEnum noticeType, Long batchId, Long closedBatchId,
                               Long retiredAlphaBatchId, Long decisionId, boolean sameStockAsRetiredAlpha,
                               String messageText) {
    }
}
