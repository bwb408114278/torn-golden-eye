package pn.torn.goldeneye.torn.service.stocks.alert.beta.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import pn.torn.goldeneye.constants.torn.SettingConstants;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockAnnualSettlementStatusEnum;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockPortfolioAnnualSettlementDAO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockPortfolioAnnualSettlementDO;
import pn.torn.goldeneye.torn.manager.setting.SysSettingManager;
import pn.torn.goldeneye.torn.service.stocks.alert.portfolio.StockPortfolioService;
import pn.torn.goldeneye.torn.service.stocks.alert.settlement.StockAnnualSettlementService;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * β策略运行时门禁 - α退役、元旦切流判定与前一年度α年度结算守卫。
 * <p>
 * 所有配置缺失、非法或依赖未就绪的场景均按Fail-Closed处理: 不切流、不阻断α原流程。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockBetaRuntimeGate {
    /**
     * 开关启用值。
     */
    private static final String SETTING_ENABLED_VALUE = "true";
    /**
     * 切流时点配置格式。
     */
    private static final DateTimeFormatter CUTOVER_TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SysSettingManager sysSettingManager;
    private final TornStockPortfolioAnnualSettlementDAO annualSettlementDAO;

    /**
     * β策略总开关是否启用。
     *
     * @return 配置值为true(忽略大小写)时返回true
     */
    public boolean isBetaEnabled() {
        String value = sysSettingManager.getSettingValue(SettingConstants.KEY_VIP_STOCK_BETA_ENABLED);
        return SETTING_ENABLED_VALUE.equalsIgnoreCase(value);
    }

    /**
     * α策略是否已退役。
     *
     * @return 退役标记为true(忽略大小写)时返回true
     */
    public boolean isAlphaRetired() {
        String value = sysSettingManager.getSettingValue(SettingConstants.KEY_VIP_STOCK_ALPHA_RETIRED);
        return SETTING_ENABLED_VALUE.equalsIgnoreCase(value);
    }

    /**
     * 解析α切换β的退役时点配置(格式{@code yyyy-MM-dd HH:mm:ss})。
     *
     * @return 切流时点;配置缺失、空白或格式非法时返回null(Fail-Closed)
     */
    public LocalDateTime getCutoverTime() {
        String raw = sysSettingManager.getSettingValue(SettingConstants.KEY_VIP_STOCK_BETA_CUTOVER_TIME);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(raw.trim(), CUTOVER_TIME_FORMATTER);
        } catch (DateTimeParseException e) {
            log.error("VIP股票β切换时点配置非法,按Fail-Closed处理: raw={}", raw);
            return null;
        }
    }

    /**
     * 判断本轮是否应进入切流决策模式。
     * <p>
     * 条件: β已启用、α未退役、切流时点合法,且本轮桶结束时刻不早于切流时点。
     * 默认切流时点2027-01-01 08:00:00下,2027-01-01 07:45决策桶(结束于08:00)正好触发。
     *
     * @param roundTime 本轮桶起点
     * @return 应执行切流决策时返回true
     */
    public boolean shouldRunCutoverDecision(LocalDateTime roundTime) {
        if (roundTime == null || !isBetaEnabled() || isAlphaRetired()) {
            return false;
        }
        LocalDateTime cutoverTime = getCutoverTime();
        return cutoverTime != null
                && !roundTime.plusMinutes(StockBetaRuleDefinition.DECISION_TO_EXECUTION_MINUTES)
                .isBefore(cutoverTime);
    }

    /**
     * 判断本轮是否应阻断α新决策与新换仓。
     *
     * @param roundTime 本轮桶起点
     * @return α已退役或到达切流决策时点时返回true
     */
    public boolean shouldBlockAlpha(LocalDateTime roundTime) {
        return isAlphaRetired() || shouldRunCutoverDecision(roundTime);
    }

    /**
     * 校验切流前一年度α年度结算是否已完成SETTLED。
     * <p>
     * 切流前必须确认 {@code VIP_ALPHA} 对 {@code cutoverTime.getYear() - 1} 已有SETTLED台账行;
     * 否则Fail-Closed阻断切流并记录ERROR日志。
     *
     * @param cutoverTime 切流时点
     * @return 上一年度已结算返回true;否则false
     */
    public boolean isPriorYearAlphaSettled(LocalDateTime cutoverTime) {
        if (cutoverTime == null) {
            log.error("VIP股票β切流-上一年度α年度结算守卫失败: 切流时点缺失,按Fail-Closed阻断切流");
            return false;
        }
        int settleYear = cutoverTime.getYear() - 1;
        TornStockPortfolioAnnualSettlementDO settled = annualSettlementDAO.selectByBusinessKey(
                StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE, settleYear, StockAnnualSettlementService.RULE_VERSION);
        if (settled == null
                || !StockAnnualSettlementStatusEnum.SETTLED.getCode().equals(settled.getSettlementStatus())) {
            log.error("VIP股票β切流-上一年度α年度结算未完成,按Fail-Closed阻断切流: portfolioCode={}, settleYear={}, status={}",
                    StockPortfolioService.VIP_ALPHA_PORTFOLIO_CODE, settleYear,
                    settled == null ? null : settled.getSettlementStatus());
            return false;
        }
        return true;
    }
}
