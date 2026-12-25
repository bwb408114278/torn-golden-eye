package pn.torn.goldeneye.torn.service.stocks.alert.beta.config;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import pn.torn.goldeneye.torn.service.stocks.alert.alpha.config.StockAlphaRuleDefinition;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * β策略固定规则定义。
 * <p>
 * 整点检查时点为 {@code [8, 13, 18, 23]},对应信号15分钟桶起点为
 * {@code 07:45 / 12:45 / 17:45 / 22:45};对应执行15分钟桶起点为决策bar起点加15分钟
 * ({@code 08:00 / 13:00 / 18:00 / 23:00})。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class StockBetaRuleDefinition {
    /**
     * β规则版本。
     */
    public static final String RULE_VERSION = "BETA_OU_1.4_V1";
    /**
     * β主策略编码: 批次primaryStrategy与通知解析识别β身份的唯一取值。
     */
    public static final String PRIMARY_STRATEGY = "BETA_OU";
    /**
     * β换仓退出原因编码。
     */
    public static final String EXIT_REASON_REBALANCE = "BETA_REBALANCE";
    /**
     * β策略退役退出原因编码。
     */
    public static final String EXIT_REASON_RETIRED = "STRATEGY_RETIRED";
    /**
     * β卖出规则版本: β只按评分切换换仓或策略退役退出,不受旧版固定退出接管。
     */
    public static final String SELL_RULE_VERSION = "BETA_REBALANCE_ONLY";
    /**
     * β仓位分配规则版本: β组合单槽100%投入。
     */
    public static final String ALLOCATION_RULE_VERSION = "BETA_100_PERCENT";
    /**
     * β消息规则版本: β批次及Wave 3通知审计共用的消息规则版本。
     */
    public static final String MESSAGE_RULE_VERSION = "BETA_V1";
    /**
     * β批次不参与旧版风格评估时写入的风格规则版本。
     */
    public static final String STYLE_RULE_VERSION = "BETA_STYLE_NOT_EVALUATED";
    /**
     * β批次不参与旧版风险评级时写入的风险规则版本。
     */
    public static final String RISK_RULE_VERSION = "BETA_RISK_NOT_EVALUATED";
    /**
     * 股票池版本。
     */
    public static final String STOCK_UNIVERSE_VERSION = "STOCKS_35_V1";
    /**
     * 股票池成员数量。
     */
    public static final int MEMBER_COUNT = 35;
    /**
     * 信号15分钟桶起点分钟数。
     */
    public static final int DECISION_BAR_MINUTE = 45;
    /**
     * 执行15分钟桶起点分钟数。
     */
    public static final int EXECUTION_BAR_MINUTE = 0;
    /**
     * 决策bar到执行bar的分钟间隔。
     */
    public static final int DECISION_TO_EXECUTION_MINUTES = 15;
    /**
     * 360小时收益回看窗口(小时)。
     */
    public static final int RET_LOOKBACK_HOURS = 360;
    /**
     * 120小时对数收益波动率窗口(小时)。
     */
    public static final int VOL_LOOKBACK_HOURS = 120;
    /**
     * 720小时收盘价Z分数窗口(小时)。
     */
    public static final int ZSCORE_LOOKBACK_HOURS = 720;
    /**
     * 快速EWMA跨度。
     */
    public static final int EWMA_FAST_SPAN = 120;
    /**
     * 慢速EWMA跨度。
     */
    public static final int EWMA_SLOW_SPAN = 480;
    /**
     * 窗口内有效观测最低占比。
     */
    public static final double MIN_VALID_RATIO = 0.85;
    /**
     * 横截面Z分数截断边界。
     */
    public static final double CS_Z_CLIP = 3.5;
    /**
     * 参与排名的最低有效股票数量。
     */
    public static final int MIN_VALID_STOCKS = 30;
    /**
     * 换仓所需最低OU评分差(严格大于该值才换仓)。
     */
    public static final BigDecimal SWITCH_THRESHOLD_DELTA = new BigDecimal("1.4000");
    /**
     * 历史小时行情加载窗口: 2000小时保证EWM(480)衰减残差小于0.03%,与无限历史Python精确对齐。
     */
    public static final int HISTORY_LOAD_HOURS = 2000;
    /**
     * 允许作为决策bar起点的小时集合。
     */
    private static final int[] DECISION_BAR_HOURS = {7, 12, 17, 22};
    /**
     * 允许作为执行bar起点的小时集合。
     */
    private static final int[] EXECUTION_BAR_HOURS = {8, 13, 18, 23};

    /**
     * 返回固定升序股票池成员(复用α冻结35股列表)。
     *
     * @return 35支股票ID
     */
    public static List<Integer> stockUniverse() {
        return StockAlphaRuleDefinition.stockUniverse();
    }

    /**
     * 判断给定桶起点是否为β决策bar(小时收盘信号bar)。
     *
     * @param roundTime 桶起点
     * @return 分钟为45且小时属于{7, 12, 17, 22}时返回true
     */
    public static boolean isDecisionBar(LocalDateTime roundTime) {
        if (roundTime == null || roundTime.getMinute() != DECISION_BAR_MINUTE) {
            return false;
        }
        return containsHour(DECISION_BAR_HOURS, roundTime.getHour());
    }

    /**
     * 判断给定桶起点是否为β执行bar。
     *
     * @param roundTime 桶起点
     * @return 分钟为0且小时属于{8, 13, 18, 23}时返回true
     */
    public static boolean isExecutionBar(LocalDateTime roundTime) {
        if (roundTime == null || roundTime.getMinute() != EXECUTION_BAR_MINUTE) {
            return false;
        }
        return containsHour(EXECUTION_BAR_HOURS, roundTime.getHour());
    }

    /**
     * 计算决策bar对应的执行bar起点。
     *
     * @param decisionBarStart 决策bar起点
     * @return 执行bar起点(决策bar起点加15分钟)
     */
    public static LocalDateTime executionBarStart(LocalDateTime decisionBarStart) {
        return decisionBarStart.plusMinutes(DECISION_TO_EXECUTION_MINUTES);
    }

    /**
     * 判断小时是否在允许集合中。
     *
     * @param hours 允许小时集合
     * @param hour  待判断小时
     * @return 命中返回true
     */
    private static boolean containsHour(int[] hours, int hour) {
        for (int allowed : hours) {
            if (allowed == hour) {
                return true;
            }
        }
        return false;
    }
}
