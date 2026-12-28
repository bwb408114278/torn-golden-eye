package pn.torn.goldeneye.torn.service.stocks.alert.portfolio;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.junit.jupiter.MockitoExtension;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockBatchStatusEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockLedgerTypeEnum;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockSlotStatusEnum;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockPortfolioSlotDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 股票组合管理服务单元测试 - 覆盖资金模型、槽位生命周期与纯计算方法
 * <p>
 * 验证 {@link StockPortfolioService} 的整数股数取整、卖出手续费扣除(0.1%)、
 * 槽位预留/占用/释放/结算的状态流转与金额正确性、入场价格偏离阈值(0.15%)的边界判定、
 * 入场过期时间计算以及组合权益计算。静态方法直接调用,实例方法通过 Mockito mock DAO 构造服务实例。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.07.24
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("股票组合管理服务测试")
class StockPortfolioServiceTest {
    /**
     * 跨组合结算用例使用的结算价格。
     */
    private static final BigDecimal SETTLEMENT_PRICE = new BigDecimal("110.00");

    private StockPortfolioService portfolioService;

    @BeforeEach
    void setUp() {
        portfolioService = new StockPortfolioService();
    }

    @Test
    @DisplayName("组合参数_ VIP_ALPHA为1槽且每槽初始资金100亿")
    void vipAlphaPortfolioParameters_areCompatible() {
        assertEquals("VIP_ALPHA", StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE);
        assertEquals(1, StockPortfolioService.VIP_ALPHA_SLOT_COUNT);
        assertEquals(0, new BigDecimal("10000000000.00").compareTo(StockPortfolioService.VIP_ALPHA_INITIAL_CASH));
        assertEquals(5, StockPortfolioService.SLOT_COUNT);
        assertEquals(0, new BigDecimal("2000000000.00").compareTo(StockPortfolioService.INITIAL_CASH));
    }


    @Test
    @DisplayName("账本校验_ FORMAL账本由组合编码区分旧版与Alpha")
    void isAlphaBatch_formalLedgerAndAlphaPortfolio_returnsTrue() {
        TornStockVirtualBatchDO batch = new TornStockVirtualBatchDO();
        batch.setLedgerType(StockLedgerTypeEnum.FORMAL.getCode());
        batch.setPortfolioCode(StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE);

        assertTrue(StockPortfolioService.isAlphaBatch(batch));
        assertFalse(StockPortfolioService.isFormalBatch(batch));
        assertTrue(portfolioService.isSlotBackedLedger(StockLedgerTypeEnum.FORMAL.getCode()));
        assertTrue(portfolioService.isSlotBackedLedger(StockLedgerTypeEnum.SHADOW_FORMAL_CANDIDATE.getCode()));
        assertFalse(portfolioService.isSlotBackedLedger(StockLedgerTypeEnum.UNLIMITED_SHADOW.getCode()));

        // α账本语义唯一宿主: 正式α与α影子同属α账本,旧版正式与无限资金影子均不属于
        assertTrue(StockPortfolioService.isAlphaLedger(batch), "正式α必须属于α账本语义");

        TornStockVirtualBatchDO alphaShadow = new TornStockVirtualBatchDO();
        alphaShadow.setLedgerType(StockLedgerTypeEnum.ALPHA_SHADOW.getCode());
        alphaShadow.setPortfolioCode(StockPortfolioService.VIP_ALPHA_SHADOW_PORTFOLIO_CODE);
        assertTrue(StockPortfolioService.isAlphaLedger(alphaShadow), "α影子必须属于α账本语义");

        TornStockVirtualBatchDO legacyFormal = new TornStockVirtualBatchDO();
        legacyFormal.setLedgerType(StockLedgerTypeEnum.FORMAL.getCode());
        legacyFormal.setPortfolioCode(StockPortfolioService.PORTFOLIO_CODE);
        assertFalse(StockPortfolioService.isAlphaLedger(legacyFormal), "旧版正式组合不属于α账本语义");

        TornStockVirtualBatchDO unlimitedShadow = new TornStockVirtualBatchDO();
        unlimitedShadow.setLedgerType(StockLedgerTypeEnum.UNLIMITED_SHADOW.getCode());
        unlimitedShadow.setPortfolioCode(StockPortfolioService.PORTFOLIO_CODE);
        assertFalse(StockPortfolioService.isAlphaLedger(unlimitedShadow), "无限资金影子不属于α账本语义");
    }

    @Test
    @DisplayName("账本校验_旧VIP_ALPHA账本类型不再作为槽位账本")
    void isSlotBackedLedger_legacyAlphaLedgerType_isRejected() {
        assertFalse(portfolioService.isSlotBackedLedger(StockLedgerTypeEnum.VIP_ALPHA.getCode()));
    }

    void calculateQuantity_2BillionDividedBy100_returns20MillionShares() {
        BigDecimal availableCash = new BigDecimal("2000000000.00");
        BigDecimal entryReferencePrice = new BigDecimal("100.00");

        Long quantity = StockPortfolioService.calculateQuantity(availableCash, entryReferencePrice);

        assertEquals(20_000_000L, quantity);
    }

    @Test
    @DisplayName("计算股数_可用资金有余款时向下取整")
    void calculateQuantity_hasRemainder_floorDown() {
        // 9999.99 / 100 = 99.9999 -> floor = 99
        BigDecimal availableCash = new BigDecimal("9999.99");
        BigDecimal entryReferencePrice = new BigDecimal("100.00");

        Long quantity = StockPortfolioService.calculateQuantity(availableCash, entryReferencePrice);

        assertEquals(99L, quantity);
    }

    @Test
    @DisplayName("净收益计算_买入100卖出100,扣除0.1%手续费后净收益为-0.1%")
    void calculateNetReturn_buy100Sell100_after0p1FeeIsMinus0p1() {
        BigDecimal entryReferencePrice = new BigDecimal("100.00");
        BigDecimal exitReferencePrice = new BigDecimal("100.00");

        BigDecimal netReturn = StockPortfolioService.calculateNetReturn(entryReferencePrice, exitReferencePrice);

        assertNotNull(netReturn);
        // 100/100 × 0.999 - 1 = -0.001
        assertEquals(0, netReturn.compareTo(new BigDecimal("-0.001")));
    }

    @Test
    @DisplayName("净收益计算_买入100卖出101,扣除0.1%手续费后净收益为正")
    void calculateNetReturn_buy100Sell101_netReturnPositive() {
        BigDecimal entryReferencePrice = new BigDecimal("100.00");
        BigDecimal exitReferencePrice = new BigDecimal("101.00");

        BigDecimal netReturn = StockPortfolioService.calculateNetReturn(entryReferencePrice, exitReferencePrice);

        assertNotNull(netReturn);
        // 101/100 × 0.999 - 1 = 1.01 × 0.999 - 1 = 0.008999 > 0
        assertTrue(netReturn.compareTo(BigDecimal.ZERO) > 0,
                "净收益应为正,实际: " + netReturn);
    }

    @ParameterizedTest
    @DisplayName("检查入场价格偏离_偏离边界判定(恰好0.15%不取消/略超取消/价格相同不取消/下跌不取消)")
    @MethodSource("entryPriceDeviationCases")
    void checkEntryPriceDeviation_boundaryCases(BigDecimal signalPrice, BigDecimal entryPrice, boolean expected) {
        boolean result = StockPortfolioService.checkEntryPriceDeviation(signalPrice, entryPrice);
        assertEquals(expected, result);
    }

    /**
     * 入场价格偏离边界测试数据
     *
     * @return 测试参数流
     */
    private static Stream<org.junit.jupiter.params.provider.Arguments> entryPriceDeviationCases() {
        return Stream.of(
                // signal=100, entry=100.15 -> deviation = 0.0015 = 阈值,严格>才取消,不取消
                org.junit.jupiter.params.provider.Arguments.of(new BigDecimal("100.0000"), new BigDecimal("100.1500"), false),
                // signal=100, entry=100.16 -> deviation = 0.0016 > 0.0015,应取消
                org.junit.jupiter.params.provider.Arguments.of(new BigDecimal("100.0000"), new BigDecimal("100.1600"), true),
                // 价格相同不取消
                org.junit.jupiter.params.provider.Arguments.of(new BigDecimal("100.00"), new BigDecimal("100.00"), false),
                // 价格下跌不因偏离取消
                org.junit.jupiter.params.provider.Arguments.of(new BigDecimal("100.00"), new BigDecimal("90.00"), false)
        );
    }

    @Test
    @DisplayName("入场过期时间_信号桶10点开始,返回10点35分")
    void calculateEntryStaleAt_signalBar10Clock_returns10Clock35() {
        LocalDateTime signalBarStart = LocalDateTime.of(2026, 7, 24, 10, 0, 0);

        LocalDateTime staleAt = StockPortfolioService.calculateEntryStaleAt(signalBarStart);

        assertNotNull(staleAt);
        assertEquals(LocalDateTime.of(2026, 7, 24, 10, 35, 0), staleAt);
    }

    // ==================== 槽位生命周期(实例方法) ====================

    @Test
    @DisplayName("预留槽位_可用槽位预留后变为RESERVED且预留金额正确")
    void reserveSlot_availableSlot_becomesReservedAndAmountCorrect() {
        TornStockPortfolioSlotDO slot = buildAvailableSlot(1);
        BigDecimal reservedAmount = new BigDecimal("500000.00");
        Long batchId = 1001L;

        portfolioService.reserveSlot(slot, reservedAmount, batchId);

        assertEquals(StockSlotStatusEnum.RESERVED.getCode(), slot.getSlotStatus());
        assertEquals(0, reservedAmount.compareTo(slot.getReservedCash()));
        assertEquals(batchId, slot.getCurrentBatchId());
    }

    @Test
    @DisplayName("占用槽位_已预留槽位建仓后变为OCCUPIED且余款转为可用现金")
    void occupySlot_reservedSlot_becomesOccupiedAndDeductAvailableCash() {
        TornStockPortfolioSlotDO slot = buildReservedSlot(1, new BigDecimal("1000000.00"));
        Long quantity = 5000L;
        BigDecimal entryReferencePrice = new BigDecimal("100.00");
        Long batchId = 2001L;
        // actualCost = 5000 × 100 = 500000, remainingCash = 1000000 - 500000 = 500000
        BigDecimal expectedAvailable = new BigDecimal("500000.00");

        portfolioService.occupySlot(slot, quantity, entryReferencePrice, batchId);

        assertEquals(StockSlotStatusEnum.OCCUPIED.getCode(), slot.getSlotStatus());
        assertEquals(0, expectedAvailable.compareTo(slot.getAvailableCash()),
                "余款应转为可用现金,期望: " + expectedAvailable + ",实际: " + slot.getAvailableCash());
        assertEquals(0, BigDecimal.ZERO.compareTo(slot.getReservedCash()),
                "预留资金应清零");
        assertEquals(batchId, slot.getCurrentBatchId());
    }

    @Test
    @DisplayName("释放槽位_已预留槽位释放后变为AVAILABLE且返还预留金额")
    void releaseSlot_reservedSlot_becomesAvailableAndReturnsReservedAmount() {
        BigDecimal reservedAmount = new BigDecimal("800000.00");
        TornStockPortfolioSlotDO slot = buildReservedSlot(1, reservedAmount);
        // availableCash初始=2000000000,释放后 = 2000000000 + 800000
        BigDecimal expectedAvailable = new BigDecimal("2000000000.00").add(reservedAmount);

        portfolioService.releaseSlot(slot);

        assertEquals(StockSlotStatusEnum.AVAILABLE.getCode(), slot.getSlotStatus());
        assertEquals(0, expectedAvailable.compareTo(slot.getAvailableCash()),
                "可用现金应返还预留金额,期望: " + expectedAvailable + ",实际: " + slot.getAvailableCash());
        assertEquals(0, BigDecimal.ZERO.compareTo(slot.getReservedCash()),
                "预留资金应清零");
        assertNull(slot.getCurrentBatchId(), "批次ID应解绑");
    }

    @Test
    @DisplayName("结算槽位_已占用槽位卖出结算后变为AVAILABLE且卖出所得回槽")
    void settleSlot_occupiedSlot_becomesAvailableAndSellProceedsReturn() {
        TornStockPortfolioSlotDO slot = buildOccupiedSlot(1, new BigDecimal("1500000000.00"));
        long quantity = 5000L;
        BigDecimal exitReferencePrice = new BigDecimal("100.00");
        // sellProceeds = 5000 × 100 × 0.999 = 499500
        BigDecimal expectedProceeds = exitReferencePrice
                .multiply(BigDecimal.valueOf(quantity))
                .multiply(StockPortfolioService.SELL_FEE_RATE);
        BigDecimal expectedAvailable = new BigDecimal("1500000000.00").add(expectedProceeds);

        portfolioService.settleSlot(slot, quantity, exitReferencePrice);

        assertEquals(StockSlotStatusEnum.AVAILABLE.getCode(), slot.getSlotStatus());
        assertEquals(0, expectedAvailable.compareTo(slot.getAvailableCash()),
                "可用现金应增加卖出所得,期望: " + expectedAvailable + ",实际: " + slot.getAvailableCash());
        assertNull(slot.getCurrentBatchId(), "批次ID应解绑");
    }

    @Test
    @DisplayName("槽位账本结算_ VIP_ALPHA卖出所得与余款回到独立槽位并保持守恒")
    void settleSlotBacked_vipAlpha_preservesRemainingCashAndSellProceeds() {
        TornStockVirtualBatchDO batch = new TornStockVirtualBatchDO();
        batch.setId(7L);
        batch.setBatchNo("ALPHA-7");
        batch.setLedgerType(StockLedgerTypeEnum.FORMAL.getCode());
        batch.setPortfolioCode(StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE);
        batch.setStocksId(1001);
        batch.setSlotId(1L);
        batch.setSlotNo(1);
        batch.setQuantity(5L);
        batch.setEntryReferencePrice(new BigDecimal("100.00"));
        batch.setExpectedExitBarTime(LocalDateTime.of(2026, 9, 5, 0, 15));
        batch.setRemainingCash(new BigDecimal("500.00"));
        TornStockPortfolioSlotDO slot = buildOccupiedSlot(1, new BigDecimal("500.00"));
        slot.setPortfolioCode(StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE);
        slot.setCurrentBatchId(7L);

        BigDecimal proceeds = portfolioService.settleSlotBacked(batch, slot, new BigDecimal("110.00"),
                StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE);

        assertEquals(0, new BigDecimal("549.45").compareTo(proceeds));
        assertEquals(0, new BigDecimal("1049.45").compareTo(slot.getAvailableCash()));
        assertEquals(0, slot.getAvailableCash().compareTo(batch.getRemainingCash().add(proceeds)));
        assertEquals(StockSlotStatusEnum.AVAILABLE.getCode(), slot.getSlotStatus());
        assertNull(slot.getCurrentBatchId());
    }

    @Test
    @DisplayName("同股不同组合_FORMAL+VIP_ALPHA与VIP_FORMAL槽位互不配对且资金不混用")
    void settleSlotBacked_sameStockCrossPortfolio_rejectsPairingInBothDirections() {
        TornStockVirtualBatchDO alphaBatch = alphaSettlementBatch(7L, "ALPHA-7");
        TornStockPortfolioSlotDO formalSlot = buildOccupiedSlot(1, new BigDecimal("500.00"));
        formalSlot.setCurrentBatchId(7L);
        BigDecimal formalAvailableBefore = formalSlot.getAvailableCash();

        assertThrows(IllegalStateException.class, () -> portfolioService.settleSlotBacked(
                alphaBatch, formalSlot, SETTLEMENT_PRICE,
                StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE));

        assertEquals(0, formalAvailableBefore.compareTo(formalSlot.getAvailableCash()),
                "α批次不得回笼正式组合槽位资金");
        assertEquals(StockSlotStatusEnum.OCCUPIED.getCode(), formalSlot.getSlotStatus());
        assertEquals(7L, formalSlot.getCurrentBatchId());

        TornStockVirtualBatchDO formalBatch = alphaSettlementBatch(8L, "FORMAL-8");
        formalBatch.setPortfolioCode(StockPortfolioService.PORTFOLIO_CODE);
        TornStockPortfolioSlotDO alphaSlot = buildOccupiedSlot(1, new BigDecimal("500.00"));
        alphaSlot.setPortfolioCode(StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE);
        alphaSlot.setCurrentBatchId(8L);
        BigDecimal alphaAvailableBefore = alphaSlot.getAvailableCash();

        assertThrows(IllegalStateException.class, () -> portfolioService.settleSlotBacked(
                formalBatch, alphaSlot, SETTLEMENT_PRICE,
                StockPortfolioService.PORTFOLIO_CODE));

        assertEquals(0, alphaAvailableBefore.compareTo(alphaSlot.getAvailableCash()),
                "正式批次不得回笼α独立槽位资金");
        assertEquals(7L, formalSlot.getCurrentBatchId());
    }

    @Test
    @DisplayName("组合参数与账本_ VIP_BETA为1槽100亿且只识别FORMAL+VIP_BETA")
    void vipBetaPortfolioParametersAndLedger_areCompatible() {
        assertEquals("VIP_BETA", StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        assertEquals(1, StockPortfolioService.VIP_BETA_SLOT_COUNT);
        assertEquals(0, new BigDecimal("10000000000.00").compareTo(StockPortfolioService.VIP_BETA_INITIAL_CASH));
        assertTrue(StockPortfolioService.isBetaPortfolio(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE));
        assertFalse(StockPortfolioService.isBetaPortfolio(StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE));
        assertFalse(StockPortfolioService.isBetaPortfolio(null));

        TornStockVirtualBatchDO betaBatch = new TornStockVirtualBatchDO();
        betaBatch.setLedgerType(StockLedgerTypeEnum.FORMAL.getCode());
        betaBatch.setPortfolioCode(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        assertTrue(StockPortfolioService.isBetaLedger(betaBatch));
        assertFalse(StockPortfolioService.isAlphaLedger(betaBatch), "β批次不得落入α语义");
        assertFalse(StockPortfolioService.isFormalBatch(betaBatch), "β批次不得落入旧版正式语义");

        betaBatch.setLedgerType(StockLedgerTypeEnum.ALPHA_SHADOW.getCode());
        assertFalse(StockPortfolioService.isBetaLedger(betaBatch), "非FORMAL账本不得识别为β账本");
        assertFalse(StockPortfolioService.isBetaLedger(null));
    }

    @Test
    @DisplayName("策略退役平仓_ β批次按0.999扣费结算回原槽并退役槽位与批次")
    void retireSlotBacked_vipBeta_preservesCashAndRetiresSlotAndBatch() {
        TornStockVirtualBatchDO batch = betaSettlementBatch(9L, "BETA-9");
        batch.setBatchStatus(StockBatchStatusEnum.OPEN.getCode());
        TornStockPortfolioSlotDO slot = buildOccupiedSlot(1, new BigDecimal("500.00"));
        slot.setPortfolioCode(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        slot.setInitialCash(StockPortfolioService.VIP_BETA_INITIAL_CASH);
        slot.setCurrentBatchId(9L);
        LocalDateTime exitTime = LocalDateTime.of(2027, 1, 1, 8, 0);
        String exitReason = "STRATEGY_RETIRED";
        BigDecimal exitPrice = new BigDecimal("110.00");

        BigDecimal proceeds = portfolioService.retireSlotBacked(slot, batch, exitPrice, exitTime, exitReason);

        BigDecimal expectedProceeds = new BigDecimal("549.45");
        BigDecimal expectedAvailable = new BigDecimal("500.00").add(expectedProceeds);
        assertEquals(0, expectedProceeds.compareTo(proceeds), "卖出所得应按0.999扣费");
        assertEquals(0, expectedAvailable.compareTo(slot.getAvailableCash()),
                "原槽可用现金应等于批次余款加扣费后卖出所得");
        assertEquals(0, slot.getAvailableCash().compareTo(batch.getRemainingCash().add(proceeds)),
                "退役平仓必须满足槽位资金守恒");
        assertEquals(0, StockPortfolioService.VIP_BETA_INITIAL_CASH.compareTo(slot.getInitialCash()),
                "初始资金不得被退役平仓改写");
        assertEquals(0, BigDecimal.ZERO.compareTo(slot.getReservedCash()), "预留资金应清零");
        assertEquals(StockSlotStatusEnum.RETIRED.getCode(), slot.getSlotStatus());
        assertNull(slot.getCurrentBatchId(), "槽位应解绑当前批次");
        assertEquals(StockBatchStatusEnum.CLOSED_RETIRED.getCode(), batch.getBatchStatus());
        assertEquals(exitTime, batch.getExitTime());
        assertEquals(0, exitPrice.compareTo(batch.getExitReferencePrice()));
        assertEquals(exitReason, batch.getExitReason());
        assertEquals(0, proceeds.compareTo(batch.getSellProceeds()));
        assertEquals(0, StockPortfolioService.calculateNetReturn(new BigDecimal("100.00"), exitPrice)
                .compareTo(batch.getNetReturn()), "批次净收益率应与退出价匹配");
        assertFalse(StockBatchStatusEnum.CLOSED_RETIRED.isActive());
    }

    @Test
    @DisplayName("策略退役平仓_ 跨组合绑定拒绝结算且不修改槽位与批次")
    void retireSlotBacked_crossPortfolio_rejectedWithoutMutation() {
        TornStockVirtualBatchDO betaBatch = betaSettlementBatch(9L, "BETA-9");
        TornStockPortfolioSlotDO alphaSlot = buildOccupiedSlot(1, new BigDecimal("500.00"));
        alphaSlot.setPortfolioCode(StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE);
        alphaSlot.setInitialCash(StockPortfolioService.VIP_ALPHA_INITIAL_CASH);
        alphaSlot.setCurrentBatchId(9L);
        LocalDateTime exitTime = LocalDateTime.of(2027, 1, 1, 8, 0);

        assertThrows(IllegalStateException.class, () -> portfolioService.retireSlotBacked(
                alphaSlot, betaBatch, SETTLEMENT_PRICE, exitTime, "STRATEGY_RETIRED"));

        assertEquals(0, new BigDecimal("500.00").compareTo(alphaSlot.getAvailableCash()));
        assertEquals(StockSlotStatusEnum.OCCUPIED.getCode(), alphaSlot.getSlotStatus());
        assertEquals(9L, alphaSlot.getCurrentBatchId());
        assertNull(betaBatch.getBatchStatus(), "校验失败不得改写批次状态");
        assertNull(betaBatch.getExitTime(), "校验失败不得写入退出时间");
    }

    /**
     * 构建同股(1001)、同槽位形状、指定组合编码的待结算批次。
     *
     * @param id      批次ID
     * @param batchNo 批次编号
     * @return 待结算批次
     */
    private TornStockVirtualBatchDO alphaSettlementBatch(Long id, String batchNo) {
        TornStockVirtualBatchDO batch = new TornStockVirtualBatchDO();
        batch.setId(id);
        batch.setBatchNo(batchNo);
        batch.setLedgerType(StockLedgerTypeEnum.FORMAL.getCode());
        batch.setPortfolioCode(StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE);
        batch.setStocksId(1001);
        batch.setSlotId(1L);
        batch.setSlotNo(1);
        batch.setQuantity(5L);
        batch.setEntryReferencePrice(new BigDecimal("100.00"));
        batch.setExpectedExitBarTime(LocalDateTime.of(2026, 9, 5, 0, 15));
        batch.setRemainingCash(new BigDecimal("500.00"));
        return batch;
    }

    /**
     * 构建绑定VIP_BETA组合的待退役批次(与α待结算批次同形状,仅组合编码不同)。
     *
     * @param id      批次ID
     * @param batchNo 批次编号
     * @return VIP_BETA待退役批次
     */
    private TornStockVirtualBatchDO betaSettlementBatch(Long id, String batchNo) {
        TornStockVirtualBatchDO batch = alphaSettlementBatch(id, batchNo);
        batch.setPortfolioCode(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        return batch;
    }

    @Test
    @DisplayName("组合权益计算_3槽可用2槽占用,权益=现金合计+仓位市值合计")
    void calculateEquity_3SlotsAvailable2Occupied_equityCorrect() {
        TornStockPortfolioSlotDO slot1 = buildAvailableSlot(1); // available=20亿,reserved=0
        TornStockPortfolioSlotDO slot2 = buildAvailableSlot(2); // available=20亿,reserved=0
        TornStockPortfolioSlotDO slot3 = buildAvailableSlot(3); // available=20亿,reserved=0
        // slot4, slot5 已占用,可用现金减少
        TornStockPortfolioSlotDO slot4 = buildOccupiedSlot(4, new BigDecimal("1500000000.00"));
        TornStockPortfolioSlotDO slot5 = buildOccupiedSlot(5, new BigDecimal("1800000000.00"));
        List<TornStockPortfolioSlotDO> slots = List.of(slot1, slot2, slot3, slot4, slot5);

        // 仓位市值映射: key=槽位ID
        Map<Long, BigDecimal> batchMarketValues = Map.of(
                slot4.getId(), new BigDecimal("520000000.00"),
                slot5.getId(), new BigDecimal("310000000.00")
        );
        // 现金合计 = 20亿×3 + 15亿 + 18亿 = 93亿
        BigDecimal expectedCash = new BigDecimal("2000000000.00").multiply(BigDecimal.valueOf(3))
                .add(new BigDecimal("1500000000.00"))
                .add(new BigDecimal("1800000000.00"));
        BigDecimal expectedEquity = expectedCash
                .add(new BigDecimal("520000000.00"))
                .add(new BigDecimal("310000000.00"));

        BigDecimal equity = portfolioService.calculateEquity(slots, batchMarketValues);

        assertEquals(0, expectedEquity.compareTo(equity),
                "组合权益应为现金合计+仓位市值合计,期望: " + expectedEquity + ",实际: " + equity);
    }

    // ==================== Helper方法 ====================

    /**
     * 构建可用槽位(状态AVAILABLE,可用资金=20亿,预留=0,无批次)
     */
    private TornStockPortfolioSlotDO buildAvailableSlot(int slotNo) {
        TornStockPortfolioSlotDO slot = new TornStockPortfolioSlotDO();
        slot.setId((long) slotNo);
        slot.setPortfolioCode(StockPortfolioService.PORTFOLIO_CODE);
        slot.setSlotNo(slotNo);
        slot.setInitialCash(StockPortfolioService.INITIAL_CASH);
        slot.setAvailableCash(StockPortfolioService.INITIAL_CASH);
        slot.setReservedCash(BigDecimal.ZERO);
        slot.setCurrentBatchId(null);
        slot.setSlotStatus(StockSlotStatusEnum.AVAILABLE.getCode());
        slot.setLockVersion(0L);
        return slot;
    }

    /**
     * 构建已预留槽位(状态RESERVED,可用资金=20亿,预留金额=参数值)
     */
    private TornStockPortfolioSlotDO buildReservedSlot(int slotNo, BigDecimal reservedAmount) {
        TornStockPortfolioSlotDO slot = buildAvailableSlot(slotNo);
        slot.setReservedCash(reservedAmount);
        slot.setCurrentBatchId(1001L);
        slot.setSlotStatus(StockSlotStatusEnum.RESERVED.getCode());
        return slot;
    }

    /**
     * 构建已占用槽位(状态OCCUPIED,可用现金=参数值,预留=0)
     */
    private TornStockPortfolioSlotDO buildOccupiedSlot(int slotNo, BigDecimal availableCash) {
        TornStockPortfolioSlotDO slot = buildAvailableSlot(slotNo);
        slot.setAvailableCash(availableCash);
        slot.setReservedCash(BigDecimal.ZERO);
        slot.setCurrentBatchId(2001L);
        slot.setSlotStatus(StockSlotStatusEnum.OCCUPIED.getCode());
        return slot;
    }
}
