package pn.torn.goldeneye.torn.service.faction.oc.planning.search;

import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshSafetyResult.SafeCandidate;

/**
 * 单个刷新向量的组合评估结果。
 *
 * @param status    评估状态
 * @param candidate 评估出的安全候选；非SAFE或预算耗尽无候选时为null
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
record VectorEvaluation(
        Status status,
        SafeCandidate candidate) {

    /**
     * 向量评估状态。
     */
    enum Status {
        SAFE, FAILED, TIMEOUT, BUDGET_EXHAUSTED
    }

    /**
     * 构造评估失败结果。
     *
     * @return 失败结果
     */
    static VectorEvaluation failed() {
        return new VectorEvaluation(Status.FAILED, null);
    }

    /**
     * 构造评估超时结果。
     *
     * @return 超时结果
     */
    static VectorEvaluation timeout() {
        return new VectorEvaluation(Status.TIMEOUT, null);
    }

    /**
     * 构造组合预算耗尽结果。
     *
     * @return 预算耗尽结果
     */
    static VectorEvaluation budgetExhausted() {
        return new VectorEvaluation(Status.BUDGET_EXHAUSTED, null);
    }
}
