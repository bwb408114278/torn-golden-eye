package pn.torn.goldeneye.torn.service.stocks.alert.beta.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pn.torn.goldeneye.constants.torn.SettingConstants;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockAnnualSettlementStatusEnum;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockPortfolioAnnualSettlementDAO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockPortfolioAnnualSettlementDO;
import pn.torn.goldeneye.torn.manager.setting.SysSettingManager;
import pn.torn.goldeneye.torn.service.stocks.alert.portfolio.StockPortfolioService;
import pn.torn.goldeneye.torn.service.stocks.alert.settlement.StockAnnualSettlementService;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * β策略运行时门禁测试: 元旦切流触发时点、α阻断边界、非法配置Fail-Closed与上一年度α结算守卫。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@DisplayName("β策略运行时门禁测试")
@ExtendWith(MockitoExtension.class)
class StockBetaRuntimeGateTest {
    @Mock
    private SysSettingManager sysSettingManager;
    @Mock
    private TornStockPortfolioAnnualSettlementDAO annualSettlementDAO;

    @Test
    @DisplayName("切流触发_2027-01-01 07:45桶结束于08:00时命中且此前不命中")
    void shouldRunCutoverDecision_boundaryAtNewYearEightOClock() {
        when(sysSettingManager.getSettingValue(SettingConstants.KEY_VIP_STOCK_BETA_ENABLED)).thenReturn("true");
        when(sysSettingManager.getSettingValue(SettingConstants.KEY_VIP_STOCK_ALPHA_RETIRED)).thenReturn("false");
        when(sysSettingManager.getSettingValue(SettingConstants.KEY_VIP_STOCK_BETA_CUTOVER_TIME))
                .thenReturn("2027-01-01 08:00:00");
        StockBetaRuntimeGate gate = new StockBetaRuntimeGate(sysSettingManager, annualSettlementDAO);

        assertEquals(LocalDateTime.of(2027, 1, 1, 8, 0), gate.getCutoverTime());
        assertTrue(gate.shouldRunCutoverDecision(LocalDateTime.of(2027, 1, 1, 7, 45)),
                "07:45决策桶结束于08:00,必须恰好触发切流决策");
        assertFalse(gate.shouldRunCutoverDecision(LocalDateTime.of(2027, 1, 1, 7, 30)),
                "07:30桶结束于07:45,早于切流时点不得触发");
        assertFalse(gate.shouldRunCutoverDecision(LocalDateTime.of(2026, 12, 31, 23, 45)),
                "旧年最后决策桶不得提前切流");
        assertTrue(gate.shouldBlockAlpha(LocalDateTime.of(2027, 1, 1, 7, 45)),
                "切流决策时点起阻断新α决策与换仓");
        assertFalse(gate.shouldBlockAlpha(LocalDateTime.of(2027, 1, 1, 7, 30)),
                "切流前正常α流程不受阻断");
    }

    @Test
    @DisplayName("α已退役_持续阻断α且不再触发切流决策")
    void retiredAlpha_blocksAlphaAndSkipsCutoverDecision() {
        when(sysSettingManager.getSettingValue(SettingConstants.KEY_VIP_STOCK_BETA_ENABLED)).thenReturn("true");
        when(sysSettingManager.getSettingValue(SettingConstants.KEY_VIP_STOCK_ALPHA_RETIRED)).thenReturn("true");
        StockBetaRuntimeGate gate = new StockBetaRuntimeGate(sysSettingManager, annualSettlementDAO);

        assertTrue(gate.isAlphaRetired());
        assertTrue(gate.shouldBlockAlpha(LocalDateTime.of(2027, 6, 1, 12, 45)));
        assertFalse(gate.shouldRunCutoverDecision(LocalDateTime.of(2027, 1, 1, 7, 45)));
    }

    @Test
    @DisplayName("切流时点非法或为空_返回null并按Fail-Closed不切流")
    void invalidCutoverTime_failsClosed() {
        when(sysSettingManager.getSettingValue(SettingConstants.KEY_VIP_STOCK_BETA_ENABLED)).thenReturn("true");
        when(sysSettingManager.getSettingValue(SettingConstants.KEY_VIP_STOCK_ALPHA_RETIRED)).thenReturn("false");
        when(sysSettingManager.getSettingValue(SettingConstants.KEY_VIP_STOCK_BETA_CUTOVER_TIME))
                .thenReturn("2027/01/01 08:00");
        StockBetaRuntimeGate gate = new StockBetaRuntimeGate(sysSettingManager, annualSettlementDAO);

        assertNull(gate.getCutoverTime());
        assertFalse(gate.shouldRunCutoverDecision(LocalDateTime.of(2027, 1, 1, 7, 45)));
    }

    @Test
    @DisplayName("上一年度α已结算SETTLED_守卫通过")
    void priorYearAlphaSettled_returnsTrue() {
        TornStockPortfolioAnnualSettlementDO row = new TornStockPortfolioAnnualSettlementDO();
        row.setSettlementStatus(StockAnnualSettlementStatusEnum.SETTLED.getCode());
        when(annualSettlementDAO.selectByBusinessKey(StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE, 2026,
                StockAnnualSettlementService.RULE_VERSION)).thenReturn(row);
        StockBetaRuntimeGate gate = new StockBetaRuntimeGate(sysSettingManager, annualSettlementDAO);

        assertTrue(gate.isPriorYearAlphaSettled(LocalDateTime.of(2027, 1, 1, 8, 0)));
    }

    @Test
    @DisplayName("上一年度α未结算或无台账_守卫失败阻断切流")
    void priorYearAlphaNotSettled_returnsFalse() {
        when(annualSettlementDAO.selectByBusinessKey(StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE, 2026,
                StockAnnualSettlementService.RULE_VERSION)).thenReturn(null);
        StockBetaRuntimeGate gate = new StockBetaRuntimeGate(sysSettingManager, annualSettlementDAO);

        assertFalse(gate.isPriorYearAlphaSettled(LocalDateTime.of(2027, 1, 1, 8, 0)));
    }
}
