package pn.torn.goldeneye.torn.service.stocks.alert.portfolio;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockCloseTypeEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockFormalReasonEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockLedgerTypeEnum;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;
import pn.torn.goldeneye.torn.service.stocks.alert.portfolio.StockBatchExitService.ExitEvaluation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 股票批次退出评估服务单元测试 - 覆盖目标、风险、时间、区间四种退出规则
 * <p>
 * 验证 {@link StockBatchExitService#evaluateExit} 的退出判定优先级与边界条件:
 * 目标退出(netReturn >= +0.8%)、风险退出(netReturn <= -1.5%)、时间退出(持有 >= 14天)、
 * 区间恢复退出(RANGE_LOWER_BUY + netReturn > 0 + position30 >= 0.60)。
 * 所有净收益计算统一扣除0.1%卖出手续费。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.07.24
 */
@DisplayName("股票批次退出评估服务测试")
class StockBatchExitServiceTest {

    private StockBatchExitService exitService;

    /**
     * 入场参考价 - 固定100元,便于计算
     */
    private static final BigDecimal ENTRY_PRICE = new BigDecimal("100.00");
    /**
     * 区间下沿买入策略标识
     */
    private static final String RANGE_LOWER_BUY = StockBatchExitService.RANGE_LOWER_BUY_STRATEGY;
    /**
     * 非区间策略标识
     */
    private static final String NON_RANGE_STRATEGY = "DEEP_MEAN_REVERSION_BUY";

    @BeforeEach
    void setUp() {
        exitService = new StockBatchExitService();
    }

    // ==================== 目标退出 ====================

    @Test
    @DisplayName("退出评估_净收益恰好+0.8%时触发目标退出")
    void evaluateExit_netReturnExactlyPlus0p8_triggersTargetExit() {
        // 直接用checkTargetExit验证边界: netReturn恰好等于0.008阈值
        ExitEvaluation result = exitService.checkTargetExit(new BigDecimal("0.008"));

        assertTrue(result.shouldExit(), "净收益恰好+0.8%应触发目标退出");
        assertEquals(StockCloseTypeEnum.CLOSED_TARGET, result.closeType());
        assertEquals(StockFormalReasonEnum.SELL_TARGET_REACHED.getCode(), result.reasonCode());
    }

    @Test
    @DisplayName("退出评估_净收益略高于+0.8%时触发目标退出")
    void evaluateExit_netReturnSlightlyAbovePlus0p8_triggersTargetExit() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now(), null);
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("0.009"));

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, null, null, null, LocalDateTime.now());

        assertTrue(result.shouldExit(), "应触发退出");
        assertEquals(StockCloseTypeEnum.CLOSED_TARGET, result.closeType());
    }

    @Test
    @DisplayName("退出评估_净收益略低于+0.8%时不触发目标退出")
    void evaluateExit_netReturnSlightlyBelowPlus0p8_notTriggerTargetExit() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now(), NON_RANGE_STRATEGY);
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("0.007"));

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, null, null, null, LocalDateTime.now());

        assertFalse(result.shouldExit(), "净收益低于0.8%且无其他退出条件,不应退出");
    }

    @Test
    @DisplayName("退出评估_β正式账本命中旧版目标退出价格_一律hold只允许换仓或退役")
    void evaluateExit_betaLedger_holdsForBetaRulesOnly() {
        LocalDateTime roundTime = LocalDateTime.now();
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("0.009"));
        TornStockVirtualBatchDO betaBatch = buildAlphaLedgerBatch(StockLedgerTypeEnum.FORMAL.getCode(),
                StockPortfolioService.VIP_BETA_PORTFOLIO_CODE, roundTime);

        ExitEvaluation result = exitService.evaluateExit(betaBatch, currentPrice, null, null, null, roundTime);

        assertFalse(result.shouldExit(), "β账本批次不得触发旧版固定止盈/止损/时间退出");
        assertFalse(result.dataInsufficient(), "β账本批次必须以通用HOLD返回");
        assertEquals(StockFormalReasonEnum.HOLD_NO_EXIT_TRIGGERED.getCode(), result.reasonCode());
        assertEquals("β策略仅允许BETA_REBALANCE换仓或STRATEGY_RETIRED策略退役退出", result.reason());
    }

    // ==================== 风险退出 ====================

    @Test
    @DisplayName("退出评估_净收益恰好-1.5%时触发风险退出")
    void evaluateExit_netReturnExactlyMinus1p5_triggersRiskExit() {
        // 直接用checkRiskExit验证边界: netReturn恰好等于-0.015阈值
        ExitEvaluation result = exitService.checkRiskExit(new BigDecimal("-0.015"));

        assertTrue(result.shouldExit(), "净收益恰好-1.5%应触发风险退出");
        assertEquals(StockCloseTypeEnum.CLOSED_RISK, result.closeType());
        assertEquals(StockFormalReasonEnum.SELL_HARD_RISK.getCode(), result.reasonCode());
    }

    @Test
    @DisplayName("退出评估_净收益略低于-1.5%时触发风险退出")
    void evaluateExit_netReturnSlightlyBelowMinus1p5_triggersRiskExit() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now(), null);
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("-0.016"));

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, null, null, null, LocalDateTime.now());

        assertTrue(result.shouldExit(), "应触发退出");
        assertEquals(StockCloseTypeEnum.CLOSED_RISK, result.closeType());
    }

    @Test
    @DisplayName("退出评估_净收益略高于-1.5%时不触发风险退出")
    void evaluateExit_netReturnSlightlyAboveMinus1p5_notTriggerRiskExit() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now(), NON_RANGE_STRATEGY);
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("-0.014"));

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, null, null, null, LocalDateTime.now());

        assertFalse(result.shouldExit(), "净收益高于-1.5%且无其他退出条件,不应退出");
    }

    // ==================== 时间退出 ====================

    @Test
    @DisplayName("退出评估_持有恰好14天时触发时间退出")
    void evaluateExit_holdExactly14Days_triggersTimeExit() {
        // entryTime = 14天前,当前价不触发目标/风险退出
        LocalDateTime entryTime = LocalDateTime.now().minusDays(14);
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, entryTime, NON_RANGE_STRATEGY);
        // netReturn = -0.001,不触发目标/风险
        ExitEvaluation result = exitService.evaluateExit(batch, ENTRY_PRICE, null, null, null, LocalDateTime.now());

        assertTrue(result.shouldExit(), "持有14天应触发退出");
        assertEquals(StockCloseTypeEnum.CLOSED_TIME, result.closeType());
        assertEquals(StockFormalReasonEnum.SELL_MAX_HOLD.getCode(), result.reasonCode());
    }

    @Test
    @DisplayName("退出评估_持有13天时不触发时间退出")
    void evaluateExit_hold13Days_notTriggerTimeExit() {
        LocalDateTime entryTime = LocalDateTime.now().minusDays(13);
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, entryTime, NON_RANGE_STRATEGY);
        // netReturn = -0.001
        ExitEvaluation result = exitService.evaluateExit(batch, ENTRY_PRICE, null, null, null, LocalDateTime.now());

        assertFalse(result.shouldExit(), "持有13天不应退出");
    }

    // ==================== 区间恢复退出 ====================

    @Test
    @DisplayName("退出评估_区间策略净收益正且position30=0.60时触发区间退出")
    void evaluateExit_rangeStrategyNetReturnPositiveAndPosition30Is0p60_triggersRangeExit() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now(), RANGE_LOWER_BUY);
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("0.003")); // netReturn > 0
        BigDecimal position30 = new BigDecimal("0.60");
        BigDecimal low30d = new BigDecimal("90.00");
        BigDecimal high30d = new BigDecimal("110.00");

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, position30, low30d, high30d, LocalDateTime.now());

        assertTrue(result.shouldExit(), "应触发退出");
        assertEquals(StockCloseTypeEnum.CLOSED_RANGE, result.closeType());
        assertEquals(StockFormalReasonEnum.SELL_RANGE_RECOVERED.getCode(), result.reasonCode());
    }

    @Test
    @DisplayName("退出评估_区间策略净收益为0时不触发区间退出")
    void evaluateExit_rangeStrategyNetReturnZero_notTriggerRangeExit() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now(), RANGE_LOWER_BUY);
        // netReturn = 0 -> currentPrice/100×0.999-1 = 0 -> currentPrice = 100/0.999
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, BigDecimal.ZERO);
        BigDecimal position30 = new BigDecimal("0.80");
        BigDecimal low30d = new BigDecimal("90.00");
        BigDecimal high30d = new BigDecimal("110.00");

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, position30, low30d, high30d, LocalDateTime.now());

        assertFalse(result.shouldExit(), "净收益为0不满足区间退出条件,不应退出");
    }

    @Test
    @DisplayName("退出评估_区间策略high30等于low30_返回不可评估而非通用HOLD")
    void evaluateExit_rangeStrategyHigh30EqualsLow30_notTriggerRangeExit() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now(), RANGE_LOWER_BUY);
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("0.005")); // netReturn > 0
        BigDecimal position30 = new BigDecimal("0.80");
        BigDecimal low30d = new BigDecimal("100.00");
        BigDecimal high30d = new BigDecimal("100.00"); // == low30d

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, position30, low30d, high30d, LocalDateTime.now());

        assertTrue(result.dataInsufficient(), "high30==low30时区间无效,应视为不可评估");
        assertNotEquals(StockFormalReasonEnum.HOLD_NO_EXIT_TRIGGERED.getCode(), result.reasonCode(),
                "区间无效不得写成通用HOLD");
    }

    @Test
    @DisplayName("退出评估_非区间策略不触发区间退出")
    void evaluateExit_nonRangeStrategy_notTriggerRangeExit() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now(), NON_RANGE_STRATEGY);
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("0.005")); // netReturn > 0
        BigDecimal position30 = new BigDecimal("0.80");
        BigDecimal low30d = new BigDecimal("90.00");
        BigDecimal high30d = new BigDecimal("110.00");

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, position30, low30d, high30d, LocalDateTime.now());

        assertFalse(result.shouldExit(), "非区间策略不触发区间退出,不应退出");
    }

    // ==================== α账本退出 ====================

    @Test
    @DisplayName("退出评估_α正式与α影子命中旧版目标退出价格_一律hold只允许ALPHA_REBALANCE")
    void evaluateExit_alphaLedger_holdsForRebalanceOnly() {
        LocalDateTime roundTime = LocalDateTime.now();
        // 该价格在旧版规则下命中目标退出(netReturn >= +0.8%),α账本必须一律hold
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("0.009"));
        List<TornStockVirtualBatchDO> alphaBatches = List.of(
                buildAlphaLedgerBatch(StockLedgerTypeEnum.FORMAL.getCode(),
                        StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE, roundTime),
                buildAlphaLedgerBatch(StockLedgerTypeEnum.ALPHA_SHADOW.getCode(),
                        StockPortfolioService.VIP_ALPHA_SHADOW_PORTFOLIO_CODE, roundTime));

        for (TornStockVirtualBatchDO alphaBatch : alphaBatches) {
            ExitEvaluation result = exitService.evaluateExit(alphaBatch, currentPrice,
                    null, null, null, roundTime);

            assertFalse(result.shouldExit(), "α账本批次不得触发旧版固定退出: portfolioCode="
                    + alphaBatch.getPortfolioCode() + ", ledgerType=" + alphaBatch.getLedgerType());
            assertFalse(result.dataInsufficient(), "α账本批次必须以通用HOLD返回,不得进入不可评估路径");
            assertEquals(StockFormalReasonEnum.HOLD_NO_EXIT_TRIGGERED.getCode(), result.reasonCode());
            assertEquals("α正式与α影子仅允许ALPHA_REBALANCE目标变化退出", result.reason(),
                    "α账本批次必须给出只允许ALPHA_REBALANCE的hold原因");
        }
    }

    // ==================== 无退出条件 ====================

    @Test
    @DisplayName("退出评估_无任何退出条件满足时返回shouldExit为false")
    void evaluateExit_noExitConditionMet_returnsShouldExitFalse() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now().minusDays(5), NON_RANGE_STRATEGY);
        BigDecimal currentPrice = ENTRY_PRICE; // netReturn = -0.001,不触发目标/风险
        BigDecimal position30 = new BigDecimal("0.50");
        BigDecimal low30d = new BigDecimal("90.00");
        BigDecimal high30d = new BigDecimal("110.00");

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, position30, low30d, high30d, LocalDateTime.now());

        assertFalse(result.shouldExit(), "无退出条件满足时不应退出");
        assertNull(result.closeType(), "shouldExit=false时closeType应为null");
        assertEquals(StockFormalReasonEnum.HOLD_NO_EXIT_TRIGGERED.getCode(), result.reasonCode());
        assertNotNull(result.reason(), "reason应描述未退出原因");
    }

    // ==================== 输入完整性契约(HOLD前置条件) ====================

    @Test
    @DisplayName("退出评估_入场参考价缺失_返回不可评估而非通用HOLD")
    void evaluateExit_entryReferencePriceMissing_returnsDataInsufficient() {
        TornStockVirtualBatchDO batch = buildOpenBatch(null, LocalDateTime.now().minusDays(5), NON_RANGE_STRATEGY);

        ExitEvaluation result = exitService.evaluateExit(batch, ENTRY_PRICE, null, null, null, LocalDateTime.now());

        assertTrue(result.dataInsufficient(), "入场参考价缺失应视为不可评估");
        assertNotEquals(StockFormalReasonEnum.HOLD_NO_EXIT_TRIGGERED.getCode(), result.reasonCode(),
                "不可评估不得写成通用HOLD");
        assertNull(result.reasonCode(), "不可评估结果reasonCode应为null");
    }

    @Test
    @DisplayName("退出评估_入场时间缺失_返回不可评估而非通用HOLD")
    void evaluateExit_entryTimeMissing_returnsDataInsufficient() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, null, NON_RANGE_STRATEGY);
        // 当前价不触发目标/风险(netReturn=-0.001),必须走到时间规则才能暴露entryTime缺失
        BigDecimal currentPrice = ENTRY_PRICE;

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, null, null, null, LocalDateTime.now());

        assertTrue(result.dataInsufficient(), "入场时间缺失应视为不可评估");
        assertNotEquals(StockFormalReasonEnum.HOLD_NO_EXIT_TRIGGERED.getCode(), result.reasonCode(),
                "不可评估不得写成通用HOLD");
    }

    @Test
    @DisplayName("退出评估_非区间批次缺特征_仍允许写通用HOLD")
    void evaluateExit_nonRangeMissingFeatures_allowsGenericHold() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now().minusDays(5), NON_RANGE_STRATEGY);
        // feature完全缺失(position30/low30d/high30d全部为null)
        BigDecimal currentPrice = ENTRY_PRICE;

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, null, null, null, LocalDateTime.now());

        assertFalse(result.dataInsufficient(), "非区间批次区间特征不属于必要输入,不应不可评估");
        assertEquals(StockFormalReasonEnum.HOLD_NO_EXIT_TRIGGERED.getCode(), result.reasonCode(),
                "非区间批次三项规则均未命中时允许写通用HOLD");
    }

    @Test
    @DisplayName("退出评估_RANGE批次缺少low30d_返回不可评估而非通用HOLD")
    void evaluateExit_rangeBatchMissingLow30_returnsDataInsufficient() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now().minusDays(5), RANGE_LOWER_BUY);
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("0.003")); // netReturn > 0
        BigDecimal position30 = new BigDecimal("0.80");
        BigDecimal high30d = new BigDecimal("110.00");

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, position30, null, high30d, LocalDateTime.now());

        assertTrue(result.dataInsufficient(), "RANGE批次缺少low30d应视为不可评估");
        assertNotEquals(StockFormalReasonEnum.HOLD_NO_EXIT_TRIGGERED.getCode(), result.reasonCode(),
                "RANGE批次特征缺失不得写成通用HOLD");
    }

    @Test
    @DisplayName("退出评估_RANGE批次缺少high30d_返回不可评估而非通用HOLD")
    void evaluateExit_rangeBatchMissingHigh30_returnsDataInsufficient() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now().minusDays(5), RANGE_LOWER_BUY);
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("0.003"));
        BigDecimal position30 = new BigDecimal("0.80");
        BigDecimal low30d = new BigDecimal("90.00");

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, position30, low30d, null, LocalDateTime.now());

        assertTrue(result.dataInsufficient(), "RANGE批次缺少high30d应视为不可评估");
        assertNotEquals(StockFormalReasonEnum.HOLD_NO_EXIT_TRIGGERED.getCode(), result.reasonCode());
    }

    @Test
    @DisplayName("退出评估_RANGE批次缺少position30_返回不可评估而非通用HOLD")
    void evaluateExit_rangeBatchMissingPosition30_returnsDataInsufficient() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now().minusDays(5), RANGE_LOWER_BUY);
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("0.003"));
        BigDecimal low30d = new BigDecimal("90.00");
        BigDecimal high30d = new BigDecimal("110.00");

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, null, low30d, high30d, LocalDateTime.now());

        assertTrue(result.dataInsufficient(), "RANGE批次缺少position30应视为不可评估");
        assertNotEquals(StockFormalReasonEnum.HOLD_NO_EXIT_TRIGGERED.getCode(), result.reasonCode());
    }

    @Test
    @DisplayName("退出评估_RANGE批次high30等于low30_返回不可评估而非通用HOLD")
    void evaluateExit_rangeBatchHigh30EqualsLow30_returnsDataInsufficient() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now().minusDays(5), RANGE_LOWER_BUY);
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("0.005"));
        BigDecimal position30 = new BigDecimal("0.80");
        BigDecimal low30d = new BigDecimal("100.00");
        BigDecimal high30d = new BigDecimal("100.00");

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, position30, low30d, high30d, LocalDateTime.now());

        assertTrue(result.dataInsufficient(), "high30<=low30时区间无效,应视为不可评估");
        assertNotEquals(StockFormalReasonEnum.HOLD_NO_EXIT_TRIGGERED.getCode(), result.reasonCode());
    }

    @Test
    @DisplayName("退出评估_RANGE批次特征完整但未命中_允许写通用HOLD")
    void evaluateExit_rangeBatchFeaturesCompleteAndNoHit_allowsGenericHold() {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, LocalDateTime.now().minusDays(5), RANGE_LOWER_BUY);
        BigDecimal currentPrice = calcPriceForNetReturn(ENTRY_PRICE, new BigDecimal("0.003")); // netReturn > 0
        BigDecimal position30 = new BigDecimal("0.50");
        BigDecimal low30d = new BigDecimal("90.00");
        BigDecimal high30d = new BigDecimal("110.00");

        ExitEvaluation result = exitService.evaluateExit(batch, currentPrice, position30, low30d, high30d, LocalDateTime.now());

        assertFalse(result.dataInsufficient(), "特征完整时不应不可评估");
        assertEquals(StockFormalReasonEnum.HOLD_NO_EXIT_TRIGGERED.getCode(), result.reasonCode(),
                "RANGE批次特征完整且区间未命中时允许写通用HOLD");
    }

    // ==================== Helper方法 ====================

    /**
     * 构建OPEN状态批次
     *
     * @param entryReferencePrice 入场参考价
     * @param entryTime           入场时间
     * @param primaryStrategy     主策略(可为null)
     * @return 构建好的批次DO
     */
    private TornStockVirtualBatchDO buildOpenBatch(BigDecimal entryReferencePrice,
                                                   LocalDateTime entryTime,
                                                   String primaryStrategy) {
        TornStockVirtualBatchDO batch = new TornStockVirtualBatchDO();
        batch.setId(1L);
        batch.setBatchNo("B20260724001");
        batch.setLedgerType("FORMAL");
        batch.setStocksId(1001);
        batch.setStocksShortname("测试股票");
        batch.setPrimaryStrategy(primaryStrategy);
        batch.setBatchStatus("OPEN");
        batch.setEntryTime(entryTime);
        batch.setEntryReferencePrice(entryReferencePrice);
        batch.setQuantity(10000L);
        if (entryReferencePrice != null) {
            batch.setInvestedCash(entryReferencePrice.multiply(BigDecimal.valueOf(10000L)));
        }
        return batch;
    }

    /**
     * 构建α账本批次(α正式或α影子)。
     *
     * @param ledgerType    账本类型编码
     * @param portfolioCode 组合编码
     * @param entryTime     入场时间
     * @return α账本OPEN批次
     */
    private TornStockVirtualBatchDO buildAlphaLedgerBatch(String ledgerType, String portfolioCode,
                                                          LocalDateTime entryTime) {
        TornStockVirtualBatchDO batch = buildOpenBatch(ENTRY_PRICE, entryTime, null);
        batch.setLedgerType(ledgerType);
        batch.setPortfolioCode(portfolioCode);
        return batch;
    }

    /**
     * 根据期望的净收益率反算当前价格
     * <p>
     * netReturn = currentPrice / entryPrice × 0.999 - 1
     * => currentPrice = (netReturn + 1) / 0.999 × entryPrice
     *
     * @param entryPrice 入场参考价
     * @param netReturn  期望净收益率
     * @return 对应的当前价格
     */
    private BigDecimal calcPriceForNetReturn(BigDecimal entryPrice, BigDecimal netReturn) {
        return netReturn.add(BigDecimal.ONE)
                .divide(StockBatchExitService.SELL_FEE_RATE, 18, RoundingMode.HALF_UP)
                .multiply(entryPrice);
    }
}
