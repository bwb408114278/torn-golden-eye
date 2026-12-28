package pn.torn.goldeneye.torn.service.stocks.alert.beta.execution;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockBatchStatusEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockSlotStatusEnum;
import pn.torn.goldeneye.repository.dao.torn.stocks.beta.TornStockBetaDecisionDAO;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockPortfolioSlotDAO;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockVirtualBatchDAO;
import pn.torn.goldeneye.repository.model.torn.stocks.beta.TornStockBetaDecisionDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockMarketBar15mDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockPortfolioSlotDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.config.StockBetaRuleDefinition;
import pn.torn.goldeneye.torn.service.stocks.alert.market.StockMarketRoundLoader.RoundSnapshot;
import pn.torn.goldeneye.torn.service.stocks.alert.portfolio.StockPortfolioService;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * β策略执行服务测试: 整数股与资金守恒、β批次身份冻结、换仓原子顺序与执行桶行情缺失Fail-Closed。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@DisplayName("β策略执行服务测试")
class StockBetaExecutionServiceTest {
    private static final LocalDateTime ROUND_TIME = LocalDateTime.of(2027, 1, 1, 8, 0);
    private static final LocalDateTime DECISION_BAR = LocalDateTime.of(2027, 1, 1, 7, 45);

    private TornStockBetaDecisionDAO betaDecisionDao;
    private TornStockPortfolioSlotDAO slotDao;
    private TornStockVirtualBatchDAO batchDao;
    private StockBetaExecutionService service;
    private AtomicReference<TornStockVirtualBatchDO> insertedBatch;

    @BeforeEach
    void setUp() {
        betaDecisionDao = mock(TornStockBetaDecisionDAO.class);
        slotDao = mock(TornStockPortfolioSlotDAO.class);
        batchDao = mock(TornStockVirtualBatchDAO.class);
        insertedBatch = new AtomicReference<>();
        service = new StockBetaExecutionService(betaDecisionDao, slotDao, batchDao, new StockPortfolioService());
    }

    @Test
    @DisplayName("初始建仓_整数股向下取整且资金守恒_批次身份冻结为β")
    void execute_initialEntry_opensPositionWithExactCashConservation() {
        TornStockBetaDecisionDO decision = decision(55L, "BETA_INITIAL_ENTRY", null, null, 7);
        decision.setSignalReferencePrice(new BigDecimal("99.00"));
        TornStockPortfolioSlotDO slot = availableBetaSlot();
        when(betaDecisionDao.selectLatestPendingByPortfolio(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE))
                .thenReturn(decision);
        when(slotDao.selectAllByPortfolioCodeForUpdate(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE))
                .thenReturn(List.of(slot));
        when(batchDao.selectActiveAlphaBatchesForUpdate(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE))
                .thenReturn(List.of());
        stubInsertReturnsNewBatch(901L);
        when(betaDecisionDao.markExecuted(55L, 901L)).thenReturn(1);
        RoundSnapshot snapshot = snapshot(bar(7, "TCC", new BigDecimal("100.50"), true));

        BetaExecutionResult result = service.execute(ROUND_TIME, snapshot);

        assertEquals(BetaExecutionResult.ResultType.INITIAL_ENTRY, result.resultType());
        assertEquals(55L, result.decisionId());
        assertSame(insertedBatch.get(), result.newBatch());
        assertFalse(result.sameStockAsRetiredAlpha());
        assertTrue(result.retiredBatches().isEmpty());
        TornStockVirtualBatchDO batch = result.newBatch();
        assertEquals(901L, batch.getId());
        assertEquals(99_502_487L, batch.getQuantity(), "floor(10,000,000,000.00 / 100.50)");
        assertEquals(0, new BigDecimal("9999999943.50").compareTo(batch.getInvestedCash()));
        assertEquals(0, new BigDecimal("56.50").compareTo(batch.getRemainingCash()));
        assertEquals(0, new BigDecimal("10000000000.00").compareTo(
                batch.getInvestedCash().add(batch.getRemainingCash())), "投入资金+余款=槽位投入前现金");
        assertEquals(StockBatchStatusEnum.OPEN.getCode(), batch.getBatchStatus());
        assertEquals(ROUND_TIME, batch.getEntryTime());
        assertEquals(ROUND_TIME, batch.getExpectedEntryBarTime());
        assertEquals(ROUND_TIME.plusMinutes(20), batch.getEntryStaleAt());
        assertEquals(DECISION_BAR, batch.getSignalTime());
        assertEquals(0, new BigDecimal("99.00").compareTo(batch.getSignalReferencePrice()));
        assertEquals(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE, batch.getPortfolioCode());
        assertEquals(StockBetaRuleDefinition.PRIMARY_STRATEGY, batch.getPrimaryStrategy());
        assertEquals(StockBetaRuleDefinition.RULE_VERSION, batch.getBuyRuleVersion());
        assertEquals(StockBetaRuleDefinition.SELL_RULE_VERSION, batch.getSellRuleVersion());
        assertEquals(StockBetaRuleDefinition.ALLOCATION_RULE_VERSION, batch.getAllocationRuleVersion());
        assertEquals(StockBetaRuleDefinition.MESSAGE_RULE_VERSION, batch.getMessageRuleVersion());
        assertEquals(StockBetaRuleDefinition.STYLE_RULE_VERSION, batch.getStyleRuleVersion());
        assertEquals(StockBetaRuleDefinition.RISK_RULE_VERSION, batch.getRiskRuleVersion());
        assertEquals(StockSlotStatusEnum.OCCUPIED.getCode(), slot.getSlotStatus());
        assertEquals(901L, slot.getCurrentBatchId());
        assertEquals(0, new BigDecimal("56.50").compareTo(slot.getAvailableCash()));
        assertEquals(0, BigDecimal.ZERO.compareTo(slot.getReservedCash()));
        verify(betaDecisionDao).markExecuted(55L, 901L);
    }

    @Test
    @DisplayName("执行桶目标行情不可用_Fail-Closed标记失败且不触达槽位批次")
    void execute_missingUsableBar_failsClosedWithoutPositionChange() {
        TornStockBetaDecisionDO decision = decision(55L, "BETA_INITIAL_ENTRY", null, null, 7);
        when(betaDecisionDao.selectLatestPendingByPortfolio(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE))
                .thenReturn(decision);
        when(betaDecisionDao.markFailed(eq(55L), contains("目标行情"))).thenReturn(1);
        RoundSnapshot snapshot = snapshot(bar(7, "TCC", new BigDecimal("100.50"), false));

        BetaExecutionResult result = service.execute(ROUND_TIME, snapshot);

        assertEquals(BetaExecutionResult.ResultType.FAILED, result.resultType());
        assertEquals(55L, result.decisionId());
        assertFalse(result.executed());
        verify(betaDecisionDao).markFailed(eq(55L), contains("目标行情"));
        verify(betaDecisionDao, never()).markExecuted(any(), any());
        verifyNoInteractions(slotDao, batchDao);
    }

    @Test
    @DisplayName("原子换仓_先关闭原仓再建新仓_回笼全部资金整数股买入且资金守恒")
    void execute_switch_closesOriginalThenOpensReplacementWithAllProceeds() {
        TornStockBetaDecisionDO decision = decision(66L, "BETA_SWITCH", 901L, 7, 8);
        TornStockVirtualBatchDO current = openBetaBatch(901L);
        TornStockPortfolioSlotDO slot = occupiedBetaSlot(current);
        when(betaDecisionDao.selectLatestPendingByPortfolio(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE))
                .thenReturn(decision);
        when(slotDao.selectAllByPortfolioCodeForUpdate(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE))
                .thenReturn(List.of(slot));
        when(batchDao.selectActiveAlphaBatchesForUpdate(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE))
                .thenReturn(List.of(current));
        stubInsertReturnsNewBatch(902L);
        when(betaDecisionDao.markExecuted(66L, 902L)).thenReturn(1);
        RoundSnapshot snapshot = snapshot(bar(7, "TCC", new BigDecimal("100.00"), true),
                bar(8, "MUN", new BigDecimal("110.00"), true));

        BetaExecutionResult result = service.execute(ROUND_TIME, snapshot);

        assertEquals(BetaExecutionResult.ResultType.REBALANCE, result.resultType());
        assertSame(current, result.closedBatch());
        assertSame(insertedBatch.get(), result.newBatch());
        assertEquals(66L, result.decisionId());
        assertEquals(StockBatchStatusEnum.CLOSED_ROTATION.getCode(), current.getBatchStatus());
        assertEquals(StockBetaRuleDefinition.EXIT_REASON_REBALANCE, current.getExitReason());
        assertEquals(ROUND_TIME, current.getExpectedExitBarTime());
        assertEquals(DECISION_BAR, current.getExitSignalTime());
        assertEquals(ROUND_TIME, current.getExitTime());
        assertEquals(0, new BigDecimal("100.00").compareTo(current.getExitReferencePrice()));
        assertEquals(0, new BigDecimal("9990.00").compareTo(current.getSellProceeds()));
        assertEquals(0, StockPortfolioService.calculateNetReturn(new BigDecimal("80.00"), new BigDecimal("100.00"))
                .compareTo(current.getNetReturn()));
        TornStockVirtualBatchDO replacement = result.newBatch();
        assertEquals(902L, replacement.getId());
        assertEquals(8, replacement.getStocksId());
        assertEquals(91L, replacement.getQuantity(), "floor((50.00+9990.00)/110.00)");
        assertEquals(0, new BigDecimal("10010.00").compareTo(replacement.getInvestedCash()));
        assertEquals(0, new BigDecimal("30.00").compareTo(replacement.getRemainingCash()));
        assertEquals(StockBatchStatusEnum.OPEN.getCode(), replacement.getBatchStatus());
        assertEquals(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE, replacement.getPortfolioCode());
        assertEquals(StockBetaRuleDefinition.PRIMARY_STRATEGY, replacement.getPrimaryStrategy());
        assertEquals(StockSlotStatusEnum.OCCUPIED.getCode(), slot.getSlotStatus());
        assertEquals(902L, slot.getCurrentBatchId());
        assertEquals(0, new BigDecimal("30.00").compareTo(slot.getAvailableCash()));
        assertEquals(0, BigDecimal.ZERO.compareTo(slot.getReservedCash()));
        assertEquals(0, new BigDecimal("50.00").add(new BigDecimal("9990.00")).compareTo(
                replacement.getInvestedCash().add(replacement.getRemainingCash())), "原余款+回笼所得=新仓投入+余款");
        InOrder order = inOrder(batchDao);
        order.verify(batchDao).updateById(current);
        order.verify(batchDao).insertIgnoreConflict(any(TornStockVirtualBatchDO.class));
        verify(betaDecisionDao).markExecuted(66L, 902L);
    }

    /**
     * 配置新批次插入与回读的模拟: 插入时写入主键,回读返回同一实例。
     *
     * @param batchId 新批次主键
     */
    private void stubInsertReturnsNewBatch(long batchId) {
        when(batchDao.insertIgnoreConflict(any(TornStockVirtualBatchDO.class))).thenAnswer(invocation -> {
            TornStockVirtualBatchDO batch = invocation.getArgument(0);
            batch.setId(batchId);
            insertedBatch.set(batch);
            return 1;
        });
        when(batchDao.selectByBatchNoForUpdate(anyString())).thenAnswer(invocation -> insertedBatch.get());
    }

    /**
     * 构建待执行β决策。
     *
     * @param id               决策ID
     * @param type             决策类型
     * @param currentBatchId   当前批次ID
     * @param currentStocksId  当前持仓股票ID
     * @param selectedStocksId 选中股票ID
     * @return 决策DO
     */
    private TornStockBetaDecisionDO decision(long id, String type, Long currentBatchId,
                                             Integer currentStocksId, Integer selectedStocksId) {
        TornStockBetaDecisionDO decision = new TornStockBetaDecisionDO();
        decision.setId(id);
        decision.setPortfolioCode(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        decision.setDecisionType(type);
        decision.setExecutionStatus("PENDING");
        decision.setDecisionBarStartTime(DECISION_BAR);
        decision.setExecutionBarStartTime(ROUND_TIME);
        decision.setCurrentBatchId(currentBatchId);
        decision.setCurrentStocksId(currentStocksId);
        decision.setSelectedStocksId(selectedStocksId);
        decision.setSignalReferencePrice(new BigDecimal("100.00"));
        return decision;
    }

    /**
     * 构建空仓可用的VIP_BETA槽位(初始10B)。
     *
     * @return 槽位
     */
    private TornStockPortfolioSlotDO availableBetaSlot() {
        TornStockPortfolioSlotDO slot = new TornStockPortfolioSlotDO();
        slot.setId(21L);
        slot.setPortfolioCode(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        slot.setSlotNo(1);
        slot.setInitialCash(StockPortfolioService.VIP_BETA_INITIAL_CASH);
        slot.setAvailableCash(new BigDecimal("10000000000.00"));
        slot.setReservedCash(BigDecimal.ZERO);
        slot.setSlotStatus(StockSlotStatusEnum.AVAILABLE.getCode());
        slot.setCurrentBatchId(null);
        return slot;
    }

    /**
     * 构建当前OPEN的VIP_BETA批次。
     *
     * @param id 批次ID
     * @return 批次
     */
    private TornStockVirtualBatchDO openBetaBatch(long id) {
        TornStockVirtualBatchDO batch = new TornStockVirtualBatchDO();
        batch.setId(id);
        batch.setBatchNo("VB-OLD");
        batch.setLedgerType("FORMAL");
        batch.setPortfolioCode(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        batch.setPrimaryStrategy(StockBetaRuleDefinition.PRIMARY_STRATEGY);
        batch.setStocksId(7);
        batch.setStocksShortname("TCC");
        batch.setSlotId(21L);
        batch.setSlotNo(1);
        batch.setBatchStatus(StockBatchStatusEnum.OPEN.getCode());
        batch.setEntryReferencePrice(new BigDecimal("80.00"));
        batch.setQuantity(100L);
        batch.setInvestedCash(new BigDecimal("8000.00"));
        batch.setRemainingCash(new BigDecimal("50.00"));
        return batch;
    }

    /**
     * 构建绑定当前OPEN批次的占用槽位。
     *
     * @param current 当前OPEN批次
     * @return 槽位
     */
    private TornStockPortfolioSlotDO occupiedBetaSlot(TornStockVirtualBatchDO current) {
        TornStockPortfolioSlotDO slot = availableBetaSlot();
        slot.setAvailableCash(new BigDecimal("50.00"));
        slot.setReservedCash(BigDecimal.ZERO);
        slot.setCurrentBatchId(current.getId());
        slot.setSlotStatus(StockSlotStatusEnum.OCCUPIED.getCode());
        return slot;
    }

    /**
     * 构建执行桶可用/不可用行情bar。
     *
     * @param stocksId  股票ID
     * @param shortname 股票简称
     * @param price     最后价格
     * @param usable    是否可用
     * @return 15分钟bar
     */
    private TornStockMarketBar15mDO bar(int stocksId, String shortname, BigDecimal price, boolean usable) {
        TornStockMarketBar15mDO bar = new TornStockMarketBar15mDO();
        bar.setStocksId(stocksId);
        bar.setStocksShortname(shortname);
        bar.setBarStartTime(ROUND_TIME);
        bar.setBarEndTime(ROUND_TIME.plusMinutes(15));
        bar.setUsable(usable);
        bar.setLastPrice(price);
        return bar;
    }

    /**
     * 构建当前轮次快照。
     *
     * @param bars 本轮bar
     * @return 轮次快照
     */
    private RoundSnapshot snapshot(TornStockMarketBar15mDO... bars) {
        return new RoundSnapshot(List.of(bars), List.of(), List.of(), List.of(), ROUND_TIME);
    }
}
