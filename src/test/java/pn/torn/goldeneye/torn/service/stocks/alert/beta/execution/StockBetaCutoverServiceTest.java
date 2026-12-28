package pn.torn.goldeneye.torn.service.stocks.alert.beta.execution;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.constants.torn.SettingConstants;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockBatchStatusEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockLedgerTypeEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockSlotStatusEnum;
import pn.torn.goldeneye.repository.dao.torn.stocks.beta.TornStockBetaDecisionDAO;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockPortfolioSlotDAO;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockVirtualBatchDAO;
import pn.torn.goldeneye.repository.model.torn.stocks.beta.TornStockBetaDecisionDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockMarketBar15mDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockPortfolioSlotDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;
import pn.torn.goldeneye.torn.manager.setting.SysSettingManager;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.config.StockBetaRuleDefinition;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.config.StockBetaRuntimeGate;
import pn.torn.goldeneye.torn.service.stocks.alert.market.StockMarketRoundLoader.RoundSnapshot;
import pn.torn.goldeneye.torn.service.stocks.alert.portfolio.StockPortfolioService;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * β切流服务测试: 全部校验通过后原子退役α/α影子并开β首单、缺失行情不部分退役、前一年度α未结算与已退役防重。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@DisplayName("β元旦切流服务测试")
class StockBetaCutoverServiceTest {
    private static final LocalDateTime CUTOVER_TIME = LocalDateTime.of(2027, 1, 1, 8, 0);
    private static final LocalDateTime ROUND_TIME = CUTOVER_TIME;
    private static final LocalDateTime DECISION_BAR = LocalDateTime.of(2027, 1, 1, 7, 45);

    private StockBetaRuntimeGate runtimeGate;
    private TornStockBetaDecisionDAO betaDecisionDao;
    private TornStockPortfolioSlotDAO slotDao;
    private TornStockVirtualBatchDAO batchDao;
    private SysSettingManager sysSettingManager;
    private StockBetaCutoverService cutoverService;

    private TornStockBetaDecisionDO decision;
    private TornStockPortfolioSlotDO alphaSlot;
    private TornStockVirtualBatchDO alphaBatch;
    private TornStockPortfolioSlotDO shadowOccupiedSlot;
    private TornStockPortfolioSlotDO shadowEmptySlot;
    private TornStockVirtualBatchDO shadowBatch;
    private TornStockPortfolioSlotDO betaSlot;
    private AtomicReference<TornStockVirtualBatchDO> insertedBetaBatch;

    @BeforeEach
    void setUp() {
        runtimeGate = mock(StockBetaRuntimeGate.class);
        betaDecisionDao = mock(TornStockBetaDecisionDAO.class);
        slotDao = mock(TornStockPortfolioSlotDAO.class);
        batchDao = mock(TornStockVirtualBatchDAO.class);
        sysSettingManager = mock(SysSettingManager.class);
        StockPortfolioService portfolioService = new StockPortfolioService();
        StockBetaExecutionService executionService =
                new StockBetaExecutionService(betaDecisionDao, slotDao, batchDao, portfolioService);
        cutoverService = new StockBetaCutoverService(runtimeGate, betaDecisionDao, slotDao, batchDao,
                portfolioService, executionService, sysSettingManager);
        insertedBetaBatch = new AtomicReference<>();

        decision = new TornStockBetaDecisionDO();
        decision.setId(77L);
        decision.setPortfolioCode(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        decision.setDecisionType("BETA_CUTOVER_ENTRY");
        decision.setExecutionStatus("PENDING");
        decision.setDecisionBarStartTime(DECISION_BAR);
        decision.setExecutionBarStartTime(ROUND_TIME);
        decision.setSelectedStocksId(10);
        decision.setSignalReferencePrice(new BigDecimal("199.00"));

        alphaSlot = slot(31L, StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE, 1, "100.00",
                StockSlotStatusEnum.OCCUPIED, 501L);
        alphaSlot.setInitialCash(StockPortfolioService.VIP_ALPHA_INITIAL_CASH);
        alphaBatch = batch(501L, StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE,
                StockLedgerTypeEnum.FORMAL.getCode(), 31L, 10, "AAA", true);
        alphaBatch.setEntryReferencePrice(new BigDecimal("190.00"));
        alphaBatch.setQuantity(100L);
        alphaBatch.setRemainingCash(new BigDecimal("100.00"));
        shadowOccupiedSlot = slot(41L, StockPortfolioService.VIP_ALPHA_SHADOW_PORTFOLIO_CODE, 1, "0.00",
                StockSlotStatusEnum.OCCUPIED, 502L);
        shadowEmptySlot = slot(42L, StockPortfolioService.VIP_ALPHA_SHADOW_PORTFOLIO_CODE, 2,
                "5000000000.00", StockSlotStatusEnum.AVAILABLE, null);
        shadowBatch = batch(502L, StockPortfolioService.VIP_ALPHA_SHADOW_PORTFOLIO_CODE,
                StockLedgerTypeEnum.ALPHA_SHADOW.getCode(), 41L, 11, "BBB", false);
        shadowBatch.setEntryReferencePrice(new BigDecimal("55.00"));
        shadowBatch.setQuantity(10L);
        shadowBatch.setRemainingCash(new BigDecimal("0.00"));
        betaSlot = slot(21L, StockPortfolioService.VIP_BETA_PORTFOLIO_CODE, 1, "10000000000.00",
                StockSlotStatusEnum.AVAILABLE, null);
        betaSlot.setInitialCash(StockPortfolioService.VIP_BETA_INITIAL_CASH);

        when(runtimeGate.isBetaEnabled()).thenReturn(true);
        when(runtimeGate.isAlphaRetired()).thenReturn(false);
        when(runtimeGate.getCutoverTime()).thenReturn(CUTOVER_TIME);
        when(runtimeGate.isPriorYearAlphaSettled(CUTOVER_TIME)).thenReturn(true);
        when(betaDecisionDao.selectLatestPendingByPortfolio(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE))
                .thenReturn(decision);
        when(betaDecisionDao.markExecuted(77L, 701L)).thenReturn(1);
        when(betaDecisionDao.markFailed(eq(77L), anyString())).thenReturn(1);
        when(slotDao.selectAllByPortfolioCodeForUpdate(StockPortfolioService.VIP_ALPHA_SHADOW_PORTFOLIO_CODE))
                .thenReturn(List.of(shadowOccupiedSlot, shadowEmptySlot));
        when(batchDao.selectActiveAlphaBatchesForUpdate(StockPortfolioService.VIP_ALPHA_SHADOW_PORTFOLIO_CODE))
                .thenReturn(List.of(shadowBatch));
        when(slotDao.selectAllByPortfolioCodeForUpdate(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE))
                .thenReturn(List.of(betaSlot));
        when(batchDao.selectActiveAlphaBatchesForUpdate(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE))
                .thenReturn(List.of());
        when(batchDao.insertIgnoreConflict(any(TornStockVirtualBatchDO.class))).thenAnswer(invocation -> {
            TornStockVirtualBatchDO batch = invocation.getArgument(0);
            batch.setId(701L);
            insertedBetaBatch.set(batch);
            return 1;
        });
        when(batchDao.selectByBatchNoForUpdate(anyString())).thenAnswer(invocation -> insertedBetaBatch.get());
    }

    @Test
    @DisplayName("全部守卫通过_原子退役α与α影子在途仓和空槽并开β首单_资金守恒且写退役标记")
    void execute_allGatesPass_retiresAlphaAndShadowAndOpensBetaFirstPosition() {
        RoundSnapshot snapshot = snapshot(bar(10, "AAA", "200.00"), bar(11, "BBB", "50.00"));

        BetaExecutionResult result = cutoverService.execute(ROUND_TIME, snapshot);

        assertEquals(BetaExecutionResult.ResultType.CUTOVER, result.resultType());
        assertEquals(77L, result.decisionId());
        assertTrue(result.sameStockAsRetiredAlpha(), "α在途仓股票10与βTop1目标股票10同股");
        assertNull(result.closedBatch());
        assertEquals(2, result.retiredBatches().size());
        assertTrue(result.retiredBatches().contains(alphaBatch));
        assertTrue(result.retiredBatches().contains(shadowBatch));
        assertSame(insertedBetaBatch.get(), result.newBatch());

        assertEquals(StockBatchStatusEnum.CLOSED_RETIRED.getCode(), alphaBatch.getBatchStatus());
        assertEquals(StockBetaRuleDefinition.EXIT_REASON_RETIRED, alphaBatch.getExitReason());
        assertEquals(ROUND_TIME, alphaBatch.getExpectedExitBarTime());
        assertEquals(ROUND_TIME, alphaBatch.getExitTime());
        assertEquals(0, new BigDecimal("200.00").compareTo(alphaBatch.getExitReferencePrice()));
        assertEquals(0, new BigDecimal("19980.00").compareTo(alphaBatch.getSellProceeds()));
        assertEquals(StockSlotStatusEnum.RETIRED.getCode(), alphaSlot.getSlotStatus());
        assertNull(alphaSlot.getCurrentBatchId());
        assertEquals(0, new BigDecimal("20080.00").compareTo(alphaSlot.getAvailableCash()),
                "α槽位余款100.00+卖出所得19980.00回笼原槽并保留为RETIRED");
        assertEquals(0, BigDecimal.ZERO.compareTo(alphaSlot.getReservedCash()));

        assertEquals(StockBatchStatusEnum.CLOSED_RETIRED.getCode(), shadowBatch.getBatchStatus());
        assertEquals(StockBetaRuleDefinition.EXIT_REASON_RETIRED, shadowBatch.getExitReason());
        assertEquals(ROUND_TIME, shadowBatch.getExpectedExitBarTime());
        assertEquals(0, new BigDecimal("50.00").compareTo(shadowBatch.getExitReferencePrice()));
        assertEquals(0, new BigDecimal("499.50").compareTo(shadowBatch.getSellProceeds()));
        assertEquals(StockSlotStatusEnum.RETIRED.getCode(), shadowOccupiedSlot.getSlotStatus());
        assertNull(shadowOccupiedSlot.getCurrentBatchId());
        assertEquals(0, new BigDecimal("499.50").compareTo(shadowOccupiedSlot.getAvailableCash()));
        assertEquals(StockSlotStatusEnum.RETIRED.getCode(), shadowEmptySlot.getSlotStatus(),
                "无在途仓的影子空槽也必须置RETIRED");
        assertEquals(0, new BigDecimal("5000000000.00").compareTo(shadowEmptySlot.getAvailableCash()),
                "空槽退役不得改动原现金余额");

        TornStockVirtualBatchDO betaBatch = result.newBatch();
        assertEquals(701L, betaBatch.getId());
        assertEquals(10, betaBatch.getStocksId());
        assertEquals(50_000_000L, betaBatch.getQuantity(), "floor(10,000,000,000.00 / 200.00)");
        assertEquals(0, new BigDecimal("10000000000.00").compareTo(betaBatch.getInvestedCash()));
        assertEquals(0, BigDecimal.ZERO.compareTo(betaBatch.getRemainingCash()));
        assertEquals(StockBatchStatusEnum.OPEN.getCode(), betaBatch.getBatchStatus());
        assertEquals(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE, betaBatch.getPortfolioCode());
        assertEquals(StockLedgerTypeEnum.FORMAL.getCode(), betaBatch.getLedgerType());
        assertEquals(StockBetaRuleDefinition.PRIMARY_STRATEGY, betaBatch.getPrimaryStrategy());
        assertEquals(StockBetaRuleDefinition.RULE_VERSION, betaBatch.getBuyRuleVersion());
        assertEquals(DECISION_BAR, betaBatch.getSignalTime());
        assertEquals(ROUND_TIME, betaBatch.getEntryTime());
        assertEquals(StockSlotStatusEnum.OCCUPIED.getCode(), betaSlot.getSlotStatus());
        assertEquals(701L, betaSlot.getCurrentBatchId());
        assertEquals(0, BigDecimal.ZERO.compareTo(betaSlot.getAvailableCash()));
        assertEquals(0, BigDecimal.ZERO.compareTo(betaSlot.getReservedCash()));
        assertEquals(0, StockPortfolioService.VIP_BETA_INITIAL_CASH.compareTo(
                betaBatch.getInvestedCash().add(betaBatch.getRemainingCash())), "β首单金额守恒于独立10B槽位");
        verify(betaDecisionDao).markExecuted(77L, 701L);
        verify(sysSettingManager).updateSetting(SettingConstants.KEY_VIP_STOCK_ALPHA_RETIRED, "true");
    }

    @Test
    @DisplayName("α影子在途仓执行桶行情缺失_Fail-Closed不部分退役不建β仓")
    void execute_missingShadowPrice_failsClosedWithoutPartialRetirement() {
        RoundSnapshot snapshot = snapshot(bar(10, "AAA", "200.00"));

        BetaExecutionResult result = cutoverService.execute(ROUND_TIME, snapshot);

        assertEquals(BetaExecutionResult.ResultType.FAILED, result.resultType());
        assertEquals(77L, result.decisionId());
        assertNull(insertedBetaBatch.get(), "不得创建β首单");
        assertEquals(StockBatchStatusEnum.OPEN.getCode(), alphaBatch.getBatchStatus(), "α在途仓保持OPEN");
        assertEquals(StockSlotStatusEnum.OCCUPIED.getCode(), alphaSlot.getSlotStatus());
        assertEquals(501L, alphaSlot.getCurrentBatchId());
        assertEquals(0, new BigDecimal("100.00").compareTo(alphaSlot.getAvailableCash()));
        assertEquals(StockBatchStatusEnum.OPEN.getCode(), shadowBatch.getBatchStatus());
        assertEquals(StockSlotStatusEnum.OCCUPIED.getCode(), shadowOccupiedSlot.getSlotStatus());
        assertEquals(StockSlotStatusEnum.AVAILABLE.getCode(), shadowEmptySlot.getSlotStatus());
        assertEquals(StockSlotStatusEnum.AVAILABLE.getCode(), betaSlot.getSlotStatus());
        assertNull(betaSlot.getCurrentBatchId());
        verify(betaDecisionDao).markFailed(eq(77L), contains("行情缺失"));
        verify(betaDecisionDao, never()).markExecuted(any(), any());
        verify(sysSettingManager, never()).updateSetting(anyString(), anyString());
        verify(batchDao, never()).updateById(any(TornStockVirtualBatchDO.class));
        verify(batchDao, never()).insertIgnoreConflict(any(TornStockVirtualBatchDO.class));
        verify(slotDao, never()).updateById(any(TornStockPortfolioSlotDO.class));
    }

    @Test
    @DisplayName("上一年度α年度结算未完成_阻断切流且不触达槽位批次")
    void execute_priorYearAlphaNotSettled_blocksCutover() {
        when(runtimeGate.isPriorYearAlphaSettled(CUTOVER_TIME)).thenReturn(false);
        RoundSnapshot snapshot = snapshot(bar(10, "AAA", "200.00"), bar(11, "BBB", "50.00"));

        BetaExecutionResult result = cutoverService.execute(ROUND_TIME, snapshot);

        assertEquals(BetaExecutionResult.ResultType.FAILED, result.resultType());
        verify(betaDecisionDao).markFailed(eq(77L), contains("年度结算"));
        verify(betaDecisionDao, never()).markExecuted(any(), any());
        verifyNoInteractions(slotDao, batchDao, sysSettingManager);
    }

    @Test
    @DisplayName("α已退役_幂等防重不重复退役且决策作废")
    void execute_alphaAlreadyRetired_doesNotRetireTwice() {
        when(runtimeGate.isAlphaRetired()).thenReturn(true);
        RoundSnapshot snapshot = snapshot(bar(10, "AAA", "200.00"), bar(11, "BBB", "50.00"));

        BetaExecutionResult result = cutoverService.execute(ROUND_TIME, snapshot);

        assertEquals(BetaExecutionResult.ResultType.FAILED, result.resultType());
        assertEquals(StockBatchStatusEnum.OPEN.getCode(), alphaBatch.getBatchStatus());
        assertEquals(StockBatchStatusEnum.OPEN.getCode(), shadowBatch.getBatchStatus());
        verify(betaDecisionDao).markFailed(eq(77L), contains("已退役"));
        verify(betaDecisionDao, never()).markExecuted(any(), any());
        verifyNoInteractions(slotDao, batchDao, sysSettingManager);
    }

    /**
     * 构建槽位。
     *
     * @param id            槽位ID
     * @param portfolioCode 组合编码
     * @param slotNo        槽位序号
     * @param availableCash 可用现金
     * @param status        槽位状态
     * @param currentBatchId 当前批次ID(空槽为null)
     * @return 槽位DO
     */
    private TornStockPortfolioSlotDO slot(long id, String portfolioCode, int slotNo, String availableCash,
                                          StockSlotStatusEnum status, Long currentBatchId) {
        TornStockPortfolioSlotDO slot = new TornStockPortfolioSlotDO();
        slot.setId(id);
        slot.setPortfolioCode(portfolioCode);
        slot.setSlotNo(slotNo);
        slot.setAvailableCash(new BigDecimal(availableCash));
        slot.setReservedCash(BigDecimal.ZERO);
        slot.setSlotStatus(status.getCode());
        slot.setCurrentBatchId(currentBatchId);
        return slot;
    }

    /**
     * 构建在途批次。
     *
     * @param id               批次ID
     * @param portfolioCode    组合编码
     * @param ledgerType       账本类型
     * @param slotId           槽位ID
     * @param stocksId         股票ID
     * @param shortname        股票简称
     * @param alpha            是否α正式组合批次
     * @return 批次DO
     */
    private TornStockVirtualBatchDO batch(long id, String portfolioCode, String ledgerType, long slotId,
                                          int stocksId, String shortname, boolean alpha) {
        TornStockVirtualBatchDO batch = new TornStockVirtualBatchDO();
        batch.setId(id);
        batch.setBatchNo((alpha ? "A-" : "AS-") + id);
        batch.setPortfolioCode(portfolioCode);
        batch.setLedgerType(ledgerType);
        batch.setPrimaryStrategy("ALPHA");
        batch.setSlotId(slotId);
        batch.setSlotNo(1);
        batch.setStocksId(stocksId);
        batch.setStocksShortname(shortname);
        batch.setBatchStatus(StockBatchStatusEnum.OPEN.getCode());
        return batch;
    }

    /**
     * 构建执行桶可用行情bar。
     *
     * @param stocksId  股票ID
     * @param shortname 股票简称
     * @param price     最后价格
     * @return 15分钟bar
     */
    private TornStockMarketBar15mDO bar(int stocksId, String shortname, String price) {
        TornStockMarketBar15mDO bar = new TornStockMarketBar15mDO();
        bar.setStocksId(stocksId);
        bar.setStocksShortname(shortname);
        bar.setBarStartTime(ROUND_TIME);
        bar.setBarEndTime(ROUND_TIME.plusMinutes(15));
        bar.setUsable(true);
        bar.setLastPrice(new BigDecimal(price));
        return bar;
    }

    /**
     * 构建当前轮次快照: 仅包含已由轮次事务加锁的α正式槽位与批次,α影子由服务自行锁定(模拟影子轨道未启用)。
     *
     * @param bars 本轮bar
     * @return 轮次快照
     */
    private RoundSnapshot snapshot(TornStockMarketBar15mDO... bars) {
        return new RoundSnapshot(List.of(bars), List.of(), List.of(alphaBatch), List.of(alphaSlot), ROUND_TIME);
    }
}
