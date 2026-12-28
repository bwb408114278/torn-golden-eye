package pn.torn.goldeneye.torn.service.stocks.alert.beta.decision;

/**
 * β策略决策类型枚举。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
public enum StockBetaDecisionTypeEnum {
    /**
     * β首次建仓(α退役后常规空仓开局)。
     */
    BETA_INITIAL_ENTRY,
    /**
     * 元旦α切换β时的首单建仓。
     */
    BETA_CUTOVER_ENTRY,
    /**
     * β评分切换换仓(TOP1评分差严格大于阈值)。
     */
    BETA_SWITCH,
    /**
     * 继续持有当前β持仓(静默,不产生执行)。
     */
    BETA_HOLD,
    /**
     * 数据不足(Fail-Closed,不产生执行)。
     */
    DATA_INSUFFICIENT;

    /**
     * 是否为本轮应进入PENDING待执行状态的建仓/换仓决策。
     *
     * @return 可执行决策返回true
     */
    public boolean isExecutable() {
        return this == BETA_INITIAL_ENTRY || this == BETA_CUTOVER_ENTRY || this == BETA_SWITCH;
    }
}
