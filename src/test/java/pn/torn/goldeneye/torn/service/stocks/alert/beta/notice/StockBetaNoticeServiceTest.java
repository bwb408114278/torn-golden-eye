package pn.torn.goldeneye.torn.service.stocks.alert.beta.notice;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockNoticeAuditDAO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockNoticeAuditDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.execution.BetaExecutionResult;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.subscription.StockBetaSubscriptionService;
import pn.torn.goldeneye.torn.service.stocks.alert.market.StockMarketClock;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.StockNoticePayloadCanonicalizer;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.StockNoticePayloadReader;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * β策略通知审计服务测试,验证三类执行结果到审计行的映射、冻结payload字段完整性、
 * 唯一键幂等跳过以及非执行结果不写库。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("β策略通知审计服务测试")
class StockBetaNoticeServiceTest {
    private static final LocalDateTime ROUND_TIME = LocalDateTime.of(2026, 12, 25, 8, 15);
    private static final LocalDateTime FROZEN_AT = LocalDateTime.of(2026, 12, 25, 8, 15, 3);
    private static final long VIP_GROUP_ID = 909796613L;

    @Mock
    private TornStockNoticeAuditDAO noticeAuditDao;
    @Mock
    private ProjectProperty projectProperty;
    @Mock
    private StockMarketClock marketClock;
    @Mock
    private StockBetaSubscriptionService subscriptionService;

    private StockBetaNoticeService service;

    @BeforeEach
    void setUp() {
        lenient().when(projectProperty.getVipGroupId()).thenReturn(VIP_GROUP_ID);
        lenient().when(marketClock.now()).thenReturn(FROZEN_AT);
        service = new StockBetaNoticeService(noticeAuditDao, projectProperty, marketClock, subscriptionService);
    }

    @Test
    @DisplayName("INITIAL_ENTRY_写PENDING的BETA_ENTRY自包含审计并立即冻结正文at名单与时间")
    void recordExecutionNotice_initialEntry_writesFrozenPendingBetaEntryAudit() {
        TornStockVirtualBatchDO newBatch = betaBatch(101L, "BB-2026-12-25-0001", "CNC", "12.34",
                LocalDateTime.of(2026, 12, 31, 8, 0));
        when(subscriptionService.listActiveSubscriberQqIds(ROUND_TIME.toLocalDate()))
                .thenReturn(List.of(1001L, 1002L));
        BetaExecutionResult result = new BetaExecutionResult(BetaExecutionResult.ResultType.INITIAL_ENTRY,
                List.of(), null, newBatch, 77L, false);

        service.recordExecutionNotice(result, ROUND_TIME);

        TornStockNoticeAuditDO notice = captureSavedNotice();
        assertEquals("BETA_ENTRY", notice.getNoticeType());
        assertEquals(101L, notice.getBatchId());
        assertEquals(ROUND_TIME.toLocalDate(), notice.getSummaryDate());
        assertEquals(ROUND_TIME, notice.getScheduledRoundTime());
        assertEquals(VIP_GROUP_ID, notice.getGroupId());
        assertEquals("PENDING", notice.getSendStatus());
        assertEquals(0, notice.getSendAttemptCount());
        assertEquals("BETA_V1", notice.getMessageRuleVersion());
        assertNull(notice.getTrackCode());
        assertNull(notice.getRebalanceGroupStatus());
        assertTrue(notice.getNoticeNo().startsWith("B"), "β通知编号必须以B前缀区分批次N/日报D/年报A/继续持有H");
        assertTrue(notice.getNoticeNo().endsWith("BETA_ENTRY"));
        assertEquals(64, notice.getPayloadHash().length());
        assertEquals(StockNoticePayloadCanonicalizer.sha256(notice.getPayloadSnapshot()), notice.getPayloadHash(),
                "payloadHash必须等于已冻结payloadSnapshot规范化后的SHA-256");

        String payload = notice.getPayloadSnapshot();
        assertTrue(payload.contains("\"messageRuleVersion\":\"BETA_V1\""), "payload中messageRuleVersion必须固定为BETA_V1");
        assertTrue(payload.contains("\"noticeType\":\"BETA_ENTRY\""));
        assertTrue(payload.contains("\"portfolioCode\":\"VIP_BETA\""));
        assertTrue(payload.contains("\"decisionId\":77"));
        assertTrue(payload.contains("\"batchId\":101"));
        assertTrue(payload.contains("\"closedBatchId\":null"));
        assertTrue(payload.contains("\"retiredAlphaBatchId\":null"));
        assertTrue(payload.contains("\"sameStockAsRetiredAlpha\":false"));
        assertTrue(payload.contains("\"atQqIds\":[1001,1002]"), "冻结@名单必须是整数数组");
        assertTrue(payload.contains("\"frozenAt\":\"2026-12-25T08:15:03\""));
        assertFrozenDelivery(notice, StockBetaNoticeRenderer.renderEntry(newBatch, ROUND_TIME),
                List.of(1001L, 1002L));
        verify(subscriptionService).listActiveSubscriberQqIds(ROUND_TIME.toLocalDate());
    }

    @Test
    @DisplayName("REBALANCE_写BETA_REBALANCE批次为新仓并固化closedBatchId与两腿文案")
    void recordExecutionNotice_rebalance_mapsBatchIdsAndFreezesRebalanceCard() {
        TornStockVirtualBatchDO closedBatch = closedBatch(201L, "BB-OLD-001", "OLD");
        TornStockVirtualBatchDO newBatch = betaBatch(202L, "BB-NEW-002", "NEW", "11.00",
                LocalDateTime.of(2027, 1, 5, 8, 0));
        when(subscriptionService.listActiveSubscriberQqIds(ROUND_TIME.toLocalDate())).thenReturn(List.of());
        BetaExecutionResult result = new BetaExecutionResult(BetaExecutionResult.ResultType.REBALANCE,
                List.of(), closedBatch, newBatch, 78L, false);

        service.recordExecutionNotice(result, ROUND_TIME);

        TornStockNoticeAuditDO notice = captureSavedNotice();
        assertEquals("BETA_REBALANCE", notice.getNoticeType());
        assertEquals(202L, notice.getBatchId(), "batchId必须为新仓批次ID");
        assertEquals(ROUND_TIME.toLocalDate(), notice.getSummaryDate());
        assertEquals("PENDING", notice.getSendStatus());
        String payload = notice.getPayloadSnapshot();
        assertTrue(payload.contains("\"batchId\":202"));
        assertTrue(payload.contains("\"closedBatchId\":201"));
        assertTrue(payload.contains("\"retiredAlphaBatchId\":null"));
        assertTrue(payload.contains("\"atQqIds\":[]"), "无订阅者时也必须显式冻结空整数数组");
        assertFrozenDelivery(notice, StockBetaNoticeRenderer.renderRebalance(closedBatch, newBatch, ROUND_TIME),
                List.of());
    }

    @Test
    @DisplayName("CUTOVER_批次为空且只挑选VIP_ALPHA正式退役仓忽略影子仓")
    void recordExecutionNotice_cutover_picksVipAlphaRetiredBatchAndIgnoresShadow() {
        TornStockVirtualBatchDO shadow = betaBatch(302L, "ASH-001", "SHADOW", "3.00", null);
        shadow.setPortfolioCode("VIP_ALPHA_SHADOW");
        TornStockVirtualBatchDO retiredAlpha = betaBatch(301L, "AB-OLD-001", "AAA", "24.00", null);
        retiredAlpha.setPortfolioCode("VIP_ALPHA");
        retiredAlpha.setExitReferencePrice(new BigDecimal("25.50"));
        retiredAlpha.setNetReturn(new BigDecimal("0.1234"));
        TornStockVirtualBatchDO newBeta = betaBatch(401L, "BB-FIRST-001", "AAA", "25.50",
                LocalDateTime.of(2027, 1, 10, 8, 0));
        when(subscriptionService.listActiveSubscriberQqIds(ROUND_TIME.toLocalDate()))
                .thenReturn(List.of(1001L));
        BetaExecutionResult result = new BetaExecutionResult(BetaExecutionResult.ResultType.CUTOVER,
                List.of(shadow, retiredAlpha), null, newBeta, 79L, true);

        service.recordExecutionNotice(result, ROUND_TIME);

        TornStockNoticeAuditDO notice = captureSavedNotice();
        assertEquals("BETA_CUTOVER", notice.getNoticeType());
        assertNull(notice.getBatchId(), "BETA_CUTOVER正文自包含,审计行batchId必须为null");
        assertEquals(ROUND_TIME.toLocalDate(), notice.getSummaryDate());
        String payload = notice.getPayloadSnapshot();
        assertTrue(payload.contains("\"batchId\":null"));
        assertTrue(payload.contains("\"closedBatchId\":null"));
        assertTrue(payload.contains("\"retiredAlphaBatchId\":301"), "只能固化VIP_ALPHA正式仓ID,忽略影子仓302");
        assertTrue(payload.contains("\"sameStockAsRetiredAlpha\":true"));
        assertTrue(payload.contains("\"decisionId\":79"));
        assertFrozenDelivery(notice, StockBetaNoticeRenderer.renderCutover(retiredAlpha, newBeta, ROUND_TIME, true),
                List.of(1001L));
        assertTrue(StockNoticePayloadReader.readFrozenMessageText(notice.getPayloadSnapshot())
                .contains(StockBetaNoticeRenderer.SAME_STOCK_TIP));
        verify(noticeAuditDao).selectBySummaryDateAndType(ROUND_TIME.toLocalDate(), "BETA_CUTOVER");
        verify(noticeAuditDao, never()).selectByBatchIdAndType(any(), any());
    }

    @Test
    @DisplayName("CUTOVER_无VIP_ALPHA在途仓时retiredAlphaBatchId为空且不渲染退场段")
    void recordExecutionNotice_cutoverWithoutAlpha_retiredAlphaIdIsNull() {
        TornStockVirtualBatchDO shadow = betaBatch(302L, "ASH-001", "SHADOW", "3.00", null);
        shadow.setPortfolioCode("VIP_ALPHA_SHADOW");
        TornStockVirtualBatchDO newBeta = betaBatch(402L, "BB-FIRST-002", "BBB", "18.80",
                LocalDateTime.of(2027, 1, 10, 8, 0));
        when(subscriptionService.listActiveSubscriberQqIds(ROUND_TIME.toLocalDate())).thenReturn(List.of());
        BetaExecutionResult result = new BetaExecutionResult(BetaExecutionResult.ResultType.CUTOVER,
                List.of(shadow), null, newBeta, 80L, false);

        service.recordExecutionNotice(result, ROUND_TIME);

        TornStockNoticeAuditDO notice = captureSavedNotice();
        String payload = notice.getPayloadSnapshot();
        assertTrue(payload.contains("\"retiredAlphaBatchId\":null"));
        assertTrue(payload.contains("\"sameStockAsRetiredAlpha\":false"));
        String message = StockNoticePayloadReader.readFrozenMessageText(payload);
        assertEquals(StockBetaNoticeRenderer.renderCutover(null, newBeta, ROUND_TIME, false), message);
        assertFalse(message.contains("原α仓退场"));
        assertFalse(message.contains(StockBetaNoticeRenderer.SAME_STOCK_TIP));
    }

    @Test
    @DisplayName("非执行结果_NONE_FAILED_null一律不写审计不查订阅名单")
    void recordExecutionNotice_nonExecutedResults_areIgnored() {
        service.recordExecutionNotice(null, ROUND_TIME);
        service.recordExecutionNotice(BetaExecutionResult.none(), ROUND_TIME);
        service.recordExecutionNotice(BetaExecutionResult.failed(13L), ROUND_TIME);

        verifyNoInteractions(noticeAuditDao);
        verifyNoInteractions(subscriptionService);
        verifyNoInteractions(marketClock);
        verify(projectProperty, never()).getVipGroupId();
    }

    @Test
    @DisplayName("重放已存在的BETA_ENTRY或BETA_REBALANCE_按batchId与类型幂等跳过不写库")
    void recordExecutionNotice_existingEntryOrRebalance_skipsDuplicateWrite() {
        TornStockNoticeAuditDO existing = new TornStockNoticeAuditDO();
        existing.setNoticeNo("B-EXISTING");
        TornStockVirtualBatchDO entry = betaBatch(101L, "BB-ENTRY-001", "CNC", "12.34",
                LocalDateTime.of(2026, 12, 31, 8, 0));
        TornStockVirtualBatchDO closed = closedBatch(201L, "BB-OLD-001", "OLD");
        TornStockVirtualBatchDO replacement = betaBatch(202L, "BB-NEW-002", "NEW", "11.00",
                LocalDateTime.of(2027, 1, 5, 8, 0));
        when(noticeAuditDao.selectByBatchIdAndType(101L, "BETA_ENTRY")).thenReturn(existing);
        when(noticeAuditDao.selectByBatchIdAndType(202L, "BETA_REBALANCE")).thenReturn(existing);
        BetaExecutionResult entryResult = new BetaExecutionResult(BetaExecutionResult.ResultType.INITIAL_ENTRY,
                List.of(), null, entry, 81L, false);
        BetaExecutionResult rebalanceResult = new BetaExecutionResult(BetaExecutionResult.ResultType.REBALANCE,
                List.of(), closed, replacement, 82L, false);

        service.recordExecutionNotice(entryResult, ROUND_TIME);
        service.recordExecutionNotice(rebalanceResult, ROUND_TIME);

        verify(noticeAuditDao).selectByBatchIdAndType(101L, "BETA_ENTRY");
        verify(noticeAuditDao).selectByBatchIdAndType(202L, "BETA_REBALANCE");
        verify(noticeAuditDao, never()).save(any());
        verify(noticeAuditDao, never()).saveBatch(any());
        verifyNoInteractions(subscriptionService);
    }

    @Test
    @DisplayName("重放已存在的BETA_CUTOVER_按summaryDate与类型幂等跳过不写库")
    void recordExecutionNotice_existingCutover_skipsDuplicateWrite() {
        TornStockNoticeAuditDO existing = new TornStockNoticeAuditDO();
        existing.setNoticeNo("B-CUTOVER-EXISTING");
        TornStockVirtualBatchDO newBeta = betaBatch(403L, "BB-FIRST-003", "CCC", "9.99",
                LocalDateTime.of(2027, 1, 10, 8, 0));
        when(noticeAuditDao.selectBySummaryDateAndType(ROUND_TIME.toLocalDate(), "BETA_CUTOVER"))
                .thenReturn(existing);
        BetaExecutionResult result = new BetaExecutionResult(BetaExecutionResult.ResultType.CUTOVER,
                List.of(), null, newBeta, 83L, false);

        service.recordExecutionNotice(result, ROUND_TIME);

        verify(noticeAuditDao).selectBySummaryDateAndType(ROUND_TIME.toLocalDate(), "BETA_CUTOVER");
        verify(noticeAuditDao, never()).selectByBatchIdAndType(any(), any());
        verify(noticeAuditDao, never()).save(any());
        verifyNoInteractions(subscriptionService);
    }

    private void assertFrozenDelivery(TornStockNoticeAuditDO notice, String expectedMessage, List<Long> expectedAt) {
        String payload = notice.getPayloadSnapshot();
        assertTrue(StockNoticePayloadReader.isAlreadyFrozen(notice), "创建时必须同时冻结正文与冻结时间");
        assertEquals(expectedMessage, StockNoticePayloadReader.readFrozenMessageText(payload));
        assertEquals(expectedMessage, StockNoticePayloadReader.readDeliverySnapshot(payload).messageText());
        assertEquals(expectedAt, StockNoticePayloadReader.readAtQqIds(payload));
        assertEquals(expectedAt, StockNoticePayloadReader.readDeliverySnapshot(payload).atQqIds());
        assertEquals(FROZEN_AT, StockNoticePayloadReader.readFrozenAt(payload));
        assertEquals(StockNoticePayloadCanonicalizer.canonicalize(payload), payload, "冻结快照必须是规范化JSON");
    }

    private TornStockNoticeAuditDO captureSavedNotice() {
        ArgumentCaptor<TornStockNoticeAuditDO> captor = ArgumentCaptor.forClass(TornStockNoticeAuditDO.class);
        verify(noticeAuditDao).save(captor.capture());
        return captor.getValue();
    }

    private TornStockVirtualBatchDO betaBatch(Long id, String batchNo, String shortname, String entryPrice,
                                              LocalDateTime followUntil) {
        TornStockVirtualBatchDO batch = new TornStockVirtualBatchDO();
        batch.setId(id);
        batch.setBatchNo(batchNo);
        batch.setPortfolioCode("VIP_BETA");
        batch.setStocksShortname(shortname);
        batch.setEntryReferencePrice(new BigDecimal(entryPrice));
        batch.setFollowUntil(followUntil);
        return batch;
    }

    private TornStockVirtualBatchDO closedBatch(Long id, String batchNo, String shortname) {
        TornStockVirtualBatchDO batch = betaBatch(id, batchNo, shortname, "10.00", null);
        batch.setExitReferencePrice(new BigDecimal("11.00"));
        batch.setNetReturn(new BigDecimal("0.0989"));
        batch.setEntryTime(LocalDateTime.of(2026, 12, 20, 8, 0));
        batch.setExitTime(LocalDateTime.of(2026, 12, 22, 15, 30));
        return batch;
    }
}
