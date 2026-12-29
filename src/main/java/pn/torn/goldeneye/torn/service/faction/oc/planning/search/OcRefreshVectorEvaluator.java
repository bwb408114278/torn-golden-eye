package pn.torn.goldeneye.torn.service.faction.oc.planning.search;

import pn.torn.goldeneye.torn.model.faction.crime.planning.*;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshSafetyResult.SafeCandidate;
import pn.torn.goldeneye.torn.service.faction.oc.planning.search.OcRefreshCombinationPlanner.Combination;
import pn.torn.goldeneye.torn.service.faction.oc.planning.search.OcRefreshVectorSearcher.CombinationBudget;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcProofWindow;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineEventScheduler;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineEventScheduler.CandidateRoot;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineEventScheduler.SimulationResult;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelinePolicy;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 时间线刷新向量代表组合评估器。用确定性代表最坏组合验证单个刷新向量，
 * 按全部代表组合做顺序无关的最坏聚合；每一档停转的可行性同时校验该档的
 * 既有义务延迟红线：零停转档零额外延迟、6小时档最多6小时、12小时档最多12小时。
 *
 * <p>本轮新刷出的随机队首人开动期限为创建时间后24小时；链后继动态生成期限
 * 在分支推进器中按完成时间后24小时计算。组合或向量评估预算耗尽时绝不返回
 * 仅验证了部分组合的半成品候选。纯内存对象，不访问数据库、HTTP或Redis。</p>
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
class OcRefreshVectorEvaluator {
    private final OcTimelineEventScheduler scheduler;
    private final OcRefreshCombinationPlanner combinationPlanner = new OcRefreshCombinationPlanner();

    /**
     * 创建组合评估器。
     *
     * @param scheduler 时间线事件推进器
     */
    OcRefreshVectorEvaluator(OcTimelineEventScheduler scheduler) {
        this.scheduler = scheduler;
    }

    /**
     * 评估单个刷新向量的全部代表组合，并返回最弱组合聚合结果；同一搜索内命中向量缓存避免重复模拟。
     *
     * @param run    本次评估的共享上下文，含现状延迟基线、向量缓存与匿名遥测
     * @param vector 待评估刷新向量
     * @return 向量评估结果；任一组合提前终止时直接返回终止状态
     */
    VectorEvaluation evaluateVector(EvaluationRun run, OcRefreshVector vector) {
        VectorEvaluation cached = run.vectorCache().get(vector);
        if (cached != null) {
            return cached;
        }
        VectorEvaluation evaluation = doEvaluateVector(run, vector);
        run.vectorCache().put(vector, evaluation);
        return evaluation;
    }

    /**
     * 执行向量评估：先判断证明窗口、模板完整性与不可证明基线，再逐代表组合评估。
     *
     * @param run    本次评估的共享上下文
     * @param vector 待评估刷新向量
     * @return 向量评估结果
     */
    private VectorEvaluation doEvaluateVector(EvaluationRun run, OcRefreshVector vector) {
        if (run.proofWindow().newRefreshBlocked() || hasMissingTemplate(run.request(), vector)) {
            return VectorEvaluation.failed();
        }
        OcRefreshWorstCase worst = new OcRefreshWorstCase();
        for (Combination combination : combinationPlanner.combinations(run.request(), vector)) {
            VectorEvaluation terminal = evaluateCombination(run, combination, worst);
            if (terminal != null) {
                return terminal;
            }
        }
        return worst.toEvaluation(vector);
    }

    /**
     * 评估一个代表组合：按零停转、均衡、收益三档顺序取首个满足可行、停转上限与既有延迟红线的档位，
     * 并归并进最坏聚合。六小时档搜索预算耗尽时继续探测十二小时档，避免直接跳过收益档。
     *
     * @param run         本次评估的共享上下文
     * @param combination 当前代表组合
     * @param worst       最坏聚合累加器
     * @return 终止结果；组合已正常归并时返回null
     */
    private VectorEvaluation evaluateCombination(EvaluationRun run, Combination combination,
                                                 OcRefreshWorstCase worst) {
        if (System.nanoTime() >= run.deadline()) {
            return VectorEvaluation.timeout();
        }
        if (!run.budget().tryConsume()) {
            return VectorEvaluation.budgetExhausted();
        }
        List<CandidateRoot> roots = candidateRoots(run.request(), combination.normalCombination(),
                combination.highCombination());
        SimulationResult zeroPause = simulate(run, roots, Duration.ZERO);
        if (zeroPause.searchBudgetExhausted()) {
            return VectorEvaluation.budgetExhausted();
        }
        if (acceptable(run, zeroPause, Duration.ZERO)) {
            worst.merge(zeroPause, roots, run.evidenceByTemplate(),
                    SafeCandidate.PauseTier.ZERO_PAUSE);
            return null;
        }
        TierDecision balanced = evaluateBalancedTier(run, roots, worst);
        if (balanced.terminal() != null) {
            return balanced.terminal();
        }
        if (balanced.merged()) {
            return null;
        }
        TierDecision profit = evaluateProfitTier(run, roots, worst);
        if (profit.terminal() != null) {
            return profit.terminal();
        }
        if (profit.merged()) {
            return null;
        }
        if (balanced.truncated()) {
            return VectorEvaluation.budgetExhausted();
        }
        return VectorEvaluation.failed();
    }

    /**
     * 评估代表组合的均衡停转档：预算耗尽只记录截断并继续尝试收益档，其余情况按红线判定。
     *
     * @param run   本次评估的共享上下文
     * @param roots 组合根义务
     * @param worst 最坏聚合累加器
     * @return 均衡档决策
     */
    private TierDecision evaluateBalancedTier(EvaluationRun run, List<CandidateRoot> roots,
                                              OcRefreshWorstCase worst) {
        if (System.nanoTime() >= run.deadline()) {
            return TierDecision.ofTerminal(VectorEvaluation.timeout());
        }
        SimulationResult balanced = simulate(run, roots,
                OcTimelinePolicy.BALANCED_MAX_NEW_PAUSE);
        if (balanced.searchBudgetExhausted()) {
            return TierDecision.ofTruncated();
        }
        if (acceptable(run, balanced, OcTimelinePolicy.BALANCED_MAX_NEW_PAUSE)) {
            worst.merge(balanced, roots, run.evidenceByTemplate(),
                    SafeCandidate.PauseTier.WITHIN_BALANCED);
            return TierDecision.ofMerged();
        }
        return TierDecision.ofNotMerged();
    }

    /**
     * 评估代表组合的收益停转档：预算耗尽或不可行时返回对应终止决策。
     *
     * @param run   本次评估的共享上下文
     * @param roots 组合根义务
     * @param worst 最坏聚合累加器
     * @return 收益档决策
     */
    private TierDecision evaluateProfitTier(EvaluationRun run, List<CandidateRoot> roots,
                                            OcRefreshWorstCase worst) {
        if (System.nanoTime() >= run.deadline()) {
            return TierDecision.ofTerminal(VectorEvaluation.timeout());
        }
        SimulationResult profit = simulate(run, roots, OcTimelinePolicy.PROFIT_MAX_NEW_PAUSE);
        if (profit.searchBudgetExhausted()) {
            return TierDecision.ofTerminal(VectorEvaluation.budgetExhausted());
        }
        if (acceptable(run, profit, OcTimelinePolicy.PROFIT_MAX_NEW_PAUSE)) {
            worst.merge(profit, roots, run.evidenceByTemplate(),
                    SafeCandidate.PauseTier.WITHIN_PROFIT);
            return TierDecision.ofMerged();
        }
        return TierDecision.ofNotMerged();
    }

    /**
     * 判断指定停转档的模拟结果是否满足可行、新增停转上限与既有义务延迟红线。
     *
     * @param run          本次评估的共享上下文
     * @param result       当前模拟结果
     * @param allowedPause 当前档位允许的单次新增停转
     * @return 满足该档位全部可行性条件时返回true
     */
    private boolean acceptable(EvaluationRun run, SimulationResult result,
                               Duration allowedPause) {
        if (!result.feasible()) {
            return false;
        }
        Duration maxPause = result.maxNewPause() == null
                ? Duration.ZERO : result.maxNewPause();
        if (allowedPause.isZero() && !maxPause.isZero()) {
            return false;
        }
        if (maxPause.compareTo(allowedPause) > 0) {
            return false;
        }
        return delayWithinRedLine(run, result.timelineValue(), allowedPause);
    }

    /**
     * 校验既有义务延迟红线：现状基线未建立时不施加红线；基线延迟不可证明时无法建立红线，
     * 保留候选安全事实但由阶段二基准不可比较统一fail-closed资格；组合自身延迟不可证明时
     * 无法证明在红线内，判定该档不可行。
     *
     * @param run          本次评估的共享上下文
     * @param value        当前组合的时间线价值摘要
     * @param allowedPause 当前档位允许的单次新增停转
     * @return 在红线内时返回true
     */
    private boolean delayWithinRedLine(EvaluationRun run, OcTimelineValueSummary value,
                                       Duration allowedPause) {
        BaselineState baseline = run.baseline();
        if (!baseline.ready() || baseline.unprovable()) {
            return true;
        }
        if (value == null || value.hasUnprovableExistingObligationDelay()) {
            return false;
        }
        Duration limit = baseline.delay().plus(
                OcTimelinePolicy.maxExistingExtraDelay(allowedPause));
        return value.existingObligationDelay().compareTo(limit) <= 0;
    }

    /**
     * 按指定允许停转时长模拟组合根义务，并记录匿名搜索遥测。
     *
     * @param run          本次评估的共享上下文
     * @param roots        组合根义务
     * @param allowedPause 允许的最大新增停转
     * @return 模拟结果
     */
    private SimulationResult simulate(EvaluationRun run, List<CandidateRoot> roots,
                                      Duration allowedPause) {
        SimulationResult result = scheduler.simulate(run.request(), roots, allowedPause,
                true, run.proofWindow().proofWindowEnd());
        run.metrics().accumulate(result);
        return result;
    }

    /**
     * 根据组合次数构造普通模板根义务与高阶链根义务。
     *
     * @param request           求解请求
     * @param normalCombination 普通池各模板出现次数
     * @param highCombination   高阶池各链出现次数
     * @return 组合根义务列表
     */
    private List<CandidateRoot> candidateRoots(OcRefreshSafetyRequest request,
                                               int[] normalCombination,
                                               int[] highCombination) {
        List<CandidateRoot> roots = new ArrayList<>();
        for (int index = 0; index < normalCombination.length; index++) {
            OcTeamDemand template = request.normalTemplates().get(index);
            for (int count = 0; count < normalCombination[index]; count++) {
                roots.add(new CandidateRoot(freshObligation(template,
                        request.planningTime(), "tpl", count), List.of()));
            }
        }
        for (int chainIndex = 0; chainIndex < highCombination.length; chainIndex++) {
            List<OcTeamDemand> chain = request.highChains().get(chainIndex);
            for (int count = 0; count < highCombination[chainIndex]; count++) {
                OcTimelineObligation root = freshObligation(chain.getFirst(),
                        request.planningTime(), "chain", count);
                roots.add(new CandidateRoot(root,
                        chain.subList(1, chain.size())));
            }
        }
        return roots;
    }

    /**
     * 为随机结果模板构造一条匿名条件随机义务：本轮新刷出的随机队首人期限为创建后24小时。
     *
     * @param template   随机结果模板
     * @param createdAt  义务创建时间
     * @param keyPrefix  匿名义务键前缀
     * @param occurrence 同模板第几次出现
     * @return 匿名条件随机义务
     */
    private OcTimelineObligation freshObligation(OcTeamDemand template,
                                                 LocalDateTime createdAt, String keyPrefix,
                                                 int occurrence) {
        LocalDateTime deadline = createdAt.plus(OcTimelinePolicy.NEW_TEAM_START_WINDOW);
        OcTeamDemand demand = new OcTeamDemand(0L, template.ocName(), template.rank(), null,
                deadline, template.chain(), template.slots(), Set.of(), Set.of());
        return new OcTimelineObligation(keyPrefix + ":" + template.rank() + ":"
                + template.ocName() + ":" + occurrence,
                OcTimelineObligation.ObligationKind.CONDITIONAL_RANDOM,
                demand, deadline, null);
    }

    /**
     * 判断刷新向量要求的模板或链是否缺失。
     *
     * @param request 求解请求
     * @param vector  待评估刷新向量
     * @return 模板缺失时返回true
     */
    private boolean hasMissingTemplate(OcRefreshSafetyRequest request, OcRefreshVector vector) {
        return vector.normalCount() > 0 && request.normalTemplates().isEmpty()
                || vector.highCount() > 0 && request.highChains().isEmpty();
    }

    /**
     * 单个代表组合的停转档决策：可返回终止评估、已归并、未归并或搜索预算截断。
     *
     * @param terminal  终止评估结果；非终止时为null
     * @param merged    是否已归并可行结果
     * @param truncated 该档模拟是否触及展开上限被截断
     */
    private record TierDecision(VectorEvaluation terminal, boolean merged, boolean truncated) {
        /**
         * 构造终止决策。
         *
         * @param terminal 终止评估结果
         * @return 终止决策
         */
        private static TierDecision ofTerminal(VectorEvaluation terminal) {
            return new TierDecision(terminal, false, false);
        }

        /**
         * 构造已归并决策。
         *
         * @return 已归并决策
         */
        private static TierDecision ofMerged() {
            return new TierDecision(null, true, false);
        }

        /**
         * 构造未归并决策。
         *
         * @return 未归并决策
         */
        private static TierDecision ofNotMerged() {
            return new TierDecision(null, false, false);
        }

        /**
         * 构造搜索预算截断决策。
         *
         * @return 截断决策
         */
        private static TierDecision ofTruncated() {
            return new TierDecision(null, false, true);
        }
    }

    /**
     * 单次向量评估的共享上下文：求解输入、组合预算、现状基线状态、向量缓存与匿名遥测。
     *
     * @param request            求解请求
     * @param evidenceByTemplate 按模板键索引的价值证据
     * @param deadline           求解截止纳秒时间
     * @param budget             组合评估预算
     * @param proofWindow        有限证明窗口
     * @param metrics            匿名搜索遥测累加器
     * @param baseline           现状延迟基线状态
     * @param vectorCache        单次搜索内的向量评估缓存
     */
    record EvaluationRun(
            OcRefreshSafetyRequest request,
            Map<String, OcValueEvidence> evidenceByTemplate,
            long deadline,
            CombinationBudget budget,
            OcProofWindow proofWindow,
            SearchMetrics metrics,
            BaselineState baseline,
            Map<OcRefreshVector, VectorEvaluation> vectorCache) {
    }

    /**
     * 现状延迟基线状态：由搜索器在评估(0,0)后写入，评估器据此对正向量施加每档延迟红线。
     */
    static final class BaselineState {
        private Duration delay;
        private boolean unprovable;

        /**
         * 接收(0,0)现状基线候选；延迟不可证明时标记为不可证明，后续正向量fail-closed。
         *
         * @param candidate (0,0)评估出的基线候选
         */
        void accept(SafeCandidate candidate) {
            OcTimelineValueSummary value = candidate == null ? null : candidate.timelineValue();
            if (value == null || value.hasUnprovableExistingObligationDelay()) {
                unprovable = true;
                return;
            }
            delay = value.existingObligationDelay();
        }

        /**
         * 判断现状基线是否已建立（含已证明延迟或不可证明状态）。
         *
         * @return 已建立时返回true
         */
        boolean ready() {
            return delay != null || unprovable;
        }

        /**
         * 判断现状延迟是否不可证明。
         *
         * @return 不可证明时返回true
         */
        boolean unprovable() {
            return unprovable;
        }

        /**
         * 获取现状基线既有义务延迟。
         *
         * @return 基线延迟；未建立或不可证明时为null
         */
        Duration delay() {
            return delay;
        }
    }

    /**
     * 单次向量搜索的匿名遥测累加器。逐模拟累计展开预算截断与替代上限命中次数，
     * 只计数不记录明细。
     */
    static final class SearchMetrics {
        private int budgetTruncations;
        private int alternativesCapHits;

        /**
         * 累计一次模拟结果中的预算命中事实。
         *
         * @param result 单次模拟结果
         */
        void accumulate(SimulationResult result) {
            if (result.searchBudgetExhausted()) {
                budgetTruncations++;
            }
            if (result.matchAlternativesCapped()) {
                alternativesCapHits++;
            }
        }

        /**
         * 获取展开上限截断的模拟次数。
         *
         * @return 预算截断次数
         */
        int budgetTruncations() {
            return budgetTruncations;
        }

        /**
         * 获取替代成员上限命中的模拟次数。
         *
         * @return 替代候选上限命中次数
         */
        int alternativesCapHits() {
            return alternativesCapHits;
        }
    }
}
