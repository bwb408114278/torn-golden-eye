package pn.torn.goldeneye.torn.service.stocks.alert.beta.execution;

import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;

import java.util.List;

/**
 * β策略单次执行结果(Wave 3 通知审计与订阅提醒的统一挂载契约)。
 * <p>
 * 由 {@link StockBetaExecutionService} 与 {@link StockBetaCutoverService} 返回:
 * <ul>
 *   <li>{@link ResultType#INITIAL_ENTRY}: 初始建仓,{@code newBatch}为新建β仓;</li>
 *   <li>{@link ResultType#REBALANCE}: 原子换仓,{@code closedBatch}为换出原仓(CLOSED_ROTATION),
 *       {@code newBatch}为新建β仓;</li>
 *   <li>{@link ResultType#CUTOVER}: 元旦切流,{@code retiredBatches}为被退役的在途仓
 *       (VIP_ALPHA与VIP_ALPHA_SHADOW),{@code newBatch}为β首单,{@code sameStockAsRetiredAlpha}
 *       表示β目标股是否与被退役的α在途仓同股;</li>
 *   <li>{@link ResultType#FAILED}: 决策已落FAILED,持仓未发生任何变动;</li>
 *   <li>{@link ResultType#NONE}: 本轮到点的无可消费β决策。</li>
 * </ul>
 *
 * @param resultType             执行结果类型
 * @param retiredBatches         被退役的原仓批次清单(CUTOVER时为α与α影子在途仓;其他类型为空)
 * @param closedBatch            换出的原仓批次(仅REBALANCE非空)
 * @param newBatch               新建β批次(INITIAL_ENTRY/REBALANCE/CUTOVER非空)
 * @param decisionId             关联的β决策ID(无关联决策时为null)
 * @param sameStockAsRetiredAlpha 切流时β目标股是否与被退役的α正式在途仓同股
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
public record BetaExecutionResult(
        ResultType resultType,
        List<TornStockVirtualBatchDO> retiredBatches,
        TornStockVirtualBatchDO closedBatch,
        TornStockVirtualBatchDO newBatch,
        Long decisionId,
        boolean sameStockAsRetiredAlpha) {

    /**
     * 规范退役批次清单不可变且非空。
     */
    public BetaExecutionResult {
        retiredBatches = retiredBatches == null ? List.of() : List.copyOf(retiredBatches);
    }

    /**
     * 本轮到点无可消费β决策的空结果。
     *
     * @return NONE结果
     */
    public static BetaExecutionResult none() {
        return new BetaExecutionResult(ResultType.NONE, List.of(), null, null, null, false);
    }

    /**
     * 决策执行失败的结果。
     *
     * @param decisionId 执行失败的β决策ID
     * @return FAILED结果
     */
    public static BetaExecutionResult failed(Long decisionId) {
        return new BetaExecutionResult(ResultType.FAILED, List.of(), null, null, decisionId, false);
    }

    /**
     * 是否产生了真实的资金/持仓变动。
     *
     * @return INITIAL_ENTRY/REBALANCE/CUTOVER返回true
     */
    public boolean executed() {
        return resultType == ResultType.INITIAL_ENTRY || resultType == ResultType.REBALANCE
                || resultType == ResultType.CUTOVER;
    }

    /**
     * β执行结果类型。
     */
    public enum ResultType {
        /**
         * 本轮到点无可消费β决策。
         */
        NONE,
        /**
         * 初始建仓。
         */
        INITIAL_ENTRY,
        /**
         * 评分切换换仓。
         */
        REBALANCE,
        /**
         * 元旦α退役切换β首单。
         */
        CUTOVER,
        /**
         * 执行失败,持仓不动。
         */
        FAILED
    }
}
