package pn.torn.goldeneye.torn.service.faction.oc.planning.search;

import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshSafetyRequest;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshSafetyResult.SafeCandidate;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshVector;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcTimelineValueSummary;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcValueEvidence;
import pn.torn.goldeneye.torn.service.faction.oc.planning.evidence.OcEconomicValueComparator;
import pn.torn.goldeneye.torn.service.faction.oc.planning.search.OcRefreshVectorEvaluator.BaselineState;
import pn.torn.goldeneye.torn.service.faction.oc.planning.search.OcRefreshVectorEvaluator.EvaluationRun;
import pn.torn.goldeneye.torn.service.faction.oc.planning.search.OcRefreshVectorEvaluator.SearchMetrics;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcProofWindow;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineEventScheduler;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelinePolicy;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcVectorSearchPort;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 时间线刷新向量搜索器。先用(0,0)建立现状延迟基线，再分别沿零停转、6小时均衡、
 * 12小时收益三档前沿做阶梯搜索：每档在固定高阶次数上二分最大可行普通次数，
 * 递增高阶次数时以上一档最大普通次数为阶梯上界；延迟红线直接参与每档可行性判定。
 *
 * <p>单次搜索内按向量缓存评估结果避免重复模拟，预算用尽、超时或截断立即停止并
 * fail-closed标记；全量收集后统一形成A1零停转基准或A2现状可恢复停转对照基准，
 * 再重判均衡与收益候选资格。纯内存对象，不访问数据库、HTTP或Redis。</p>
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
public class OcRefreshVectorSearcher implements OcVectorSearchPort {
    /**
     * 组合评估预算：覆盖三档前沿确定性搜索的最大代表组合尝试次数；时间预算仅作兜底。
     */
    private static final int MAX_COMBINATION_EVALUATIONS = 500;

    private static final List<SafeCandidate.PauseTier> FRONTIER_TIERS = List.of(
            SafeCandidate.PauseTier.ZERO_PAUSE,
            SafeCandidate.PauseTier.WITHIN_BALANCED,
            SafeCandidate.PauseTier.WITHIN_PROFIT);

    private static final OcEconomicValueComparator VALUE_COMPARATOR =
            new OcEconomicValueComparator();

    private final int maxSearch;
    private final OcRefreshVectorEvaluator evaluator;

    /**
     * 创建刷新向量搜索器。
     *
     * @param maxSearch 单个池的最大搜索次数
     * @param evaluator 单向量组合评估器
     */
    OcRefreshVectorSearcher(int maxSearch, OcRefreshVectorEvaluator evaluator) {
        this.maxSearch = maxSearch;
        this.evaluator = evaluator;
    }

    /**
     * 创建自带组合评估器的刷新向量搜索器。
     *
     * @param maxSearch 单个池的最大搜索次数
     * @param scheduler 时间线事件推进器
     */
    public OcRefreshVectorSearcher(int maxSearch, OcTimelineEventScheduler scheduler) {
        this(maxSearch, new OcRefreshVectorEvaluator(scheduler));
    }

    /**
     * 沿三档前沿阶梯搜索全部已证明安全的普通池与高阶池向量，并完成阶段二基准收敛。
     *
     * @param request            求解请求
     * @param evidenceByTemplate 按模板键索引的价值证据
     * @param deadline           求解截止纳秒时间
     * @param proofWindow        由引擎统一计算的有限证明窗口
     * @return 向量搜索结果
     */
    @Override
    public OcVectorSearchOutcome search(OcRefreshSafetyRequest request,
                                        Map<String, OcValueEvidence> evidenceByTemplate,
                                        long deadline,
                                        OcProofWindow proofWindow) {
        CombinationBudget budget = new CombinationBudget(MAX_COMBINATION_EVALUATIONS);
        SearchMetrics metrics = new SearchMetrics();
        EvaluationRun run = new EvaluationRun(request, evidenceByTemplate, deadline, budget,
                proofWindow, metrics, new BaselineState(), new LinkedHashMap<>());
        SearchContext context = new SearchContext(run);
        OcRefreshVector zeroVector = new OcRefreshVector(0, 0);
        initializeBaseline(context, zeroVector, evaluator.evaluateVector(run, zeroVector));
        if (context.baselineReady && !context.stopped()) {
            walkFrontier(context);
        }
        return finish(context, budget, metrics);
    }

    /**
     * 判断已证明安全的候选是否触及单池搜索上限。
     *
     * @param candidates 已证明安全的候选集合
     * @return 任一池次数达到搜索上限时返回true
     */
    @Override
    public boolean touchesSearchLimit(List<SafeCandidate> candidates) {
        return candidates.stream().anyMatch(candidate ->
                candidate.vector().normalCount() == maxSearch
                        || candidate.vector().highCount() == maxSearch);
    }

    /**
     * 处理(0,0)基线评估结果：仅完整评估成功时写入现状延迟基线并记录零向量候选。
     *
     * @param context    搜索上下文
     * @param vector     零向量
     * @param evaluation 零向量评估结果
     */
    private void initializeBaseline(SearchContext context, OcRefreshVector vector,
                                    VectorEvaluation evaluation) {
        if (evaluation.status() == VectorEvaluation.Status.TIMEOUT) {
            context.timedOut = true;
            return;
        }
        if (evaluation.status() == VectorEvaluation.Status.BUDGET_EXHAUSTED) {
            context.budgetStopped = true;
            return;
        }
        if (evaluation.status() != VectorEvaluation.Status.SAFE
                || evaluation.candidate() == null) {
            return;
        }
        context.data(vector, evaluation.candidate());
        context.run.baseline().accept(evaluation.candidate());
        context.baselineReady = true;
    }

    /**
     * 顺序遍历零停转、均衡、收益三档前沿。
     *
     * @param context 搜索上下文
     */
    private void walkFrontier(SearchContext context) {
        for (SafeCandidate.PauseTier tier : FRONTIER_TIERS) {
            if (!walkTier(context, tier)) {
                return;
            }
        }
    }

    /**
     * 沿指定停转档位递增高阶次数，阶梯式追踪每个高阶次数下的最大可行普通次数。
     *
     * @param context 搜索上下文
     * @param tier    当前停转档位
     * @return 可继续下一档时返回true；超时或预算耗尽时返回false
     */
    private boolean walkTier(SearchContext context, SafeCandidate.PauseTier tier) {
        int normalUpper = maxSearch;
        for (int high = 0; high <= maxSearch; high++) {
            int maxNormal = findMaxNormal(context, high, normalUpper, tier);
            if (context.stopped()) {
                return false;
            }
            if (maxNormal < 0) {
                return true;
            }
            normalUpper = maxNormal;
        }
        return true;
    }

    /**
     * 在给定高阶次数与普通次数上界内二分查找当前档位最大可行普通次数。
     *
     * @param context    搜索上下文
     * @param high       高阶次数
     * @param upperBound 普通次数上界
     * @param tier       当前停转档位
     * @return 最大可行普通次数；不存在时返回-1
     */
    private int findMaxNormal(SearchContext context, int high, int upperBound,
                              SafeCandidate.PauseTier tier) {
        int low = 0;
        int highBound = upperBound;
        int best = -1;
        while (low <= highBound) {
            int mid = (low + highBound) >>> 1;
            ProbeResult probe = probe(context, new OcRefreshVector(mid, high), tier);
            if (probe == ProbeResult.STOP_TIMEOUT || probe == ProbeResult.STOP_BUDGET) {
                return -1;
            }
            if (probe == ProbeResult.FEASIBLE) {
                best = mid;
                low = mid + 1;
            } else {
                highBound = mid - 1;
            }
        }
        return best;
    }

    /**
     * 探测单个向量在指定停转档位下是否可行；可行时归入安全候选集合，必要时标记全局停止状态。
     *
     * @param context 搜索上下文
     * @param vector  待探测刷新向量
     * @param tier    当前停转档位
     * @return 探测结果
     */
    private ProbeResult probe(SearchContext context, OcRefreshVector vector,
                              SafeCandidate.PauseTier tier) {
        VectorEvaluation evaluation = evaluator.evaluateVector(context.run, vector);
        if (evaluation.status() == VectorEvaluation.Status.TIMEOUT) {
            context.timedOut = true;
            return ProbeResult.STOP_TIMEOUT;
        }
        if (evaluation.status() == VectorEvaluation.Status.BUDGET_EXHAUSTED) {
            context.budgetStopped = true;
            return ProbeResult.STOP_BUDGET;
        }
        if (evaluation.status() != VectorEvaluation.Status.SAFE
                || evaluation.candidate() == null) {
            return ProbeResult.INFEASIBLE;
        }
        if (evaluation.candidate().pauseTier().compareTo(tier) > 0) {
            return ProbeResult.INFEASIBLE;
        }
        context.data(vector, evaluation.candidate());
        return ProbeResult.FEASIBLE;
    }

    /**
     * 汇总搜索事实：确定A1零停转基准或A2现状可恢复停转对照基准，并按完整性重判候选资格。
     *
     * @param context 搜索上下文
     * @param budget  组合预算
     * @param metrics 匿名遥测
     * @return 向量搜索结果
     */
    private OcVectorSearchOutcome finish(SearchContext context, CombinationBudget budget,
                                         SearchMetrics metrics) {
        boolean timedOut = context.timedOut;
        boolean budgetExhausted = budget.exhausted() || context.budgetStopped;
        List<SafeCandidate> raw = new ArrayList<>(context.safe.values());
        SafeCandidate zeroBaseline = VALUE_COMPARATOR.bestZeroPauseBaseline(raw);
        SafeCandidate recoveryBaseline = findRecoveryBaseline(raw, zeroBaseline);
        boolean frontierComplete = !timedOut && !budgetExhausted
                && metrics.budgetTruncations() == 0
                && !touchesSearchLimit(raw);
        boolean zeroComparable = frontierComplete && isComparableBaseline(zeroBaseline);
        boolean recoveryComparable = frontierComplete && zeroBaseline == null
                && isComparableBaseline(recoveryBaseline);
        List<SafeCandidate> finalized = raw.stream()
                .map(candidate -> finalizeCandidate(candidate, zeroBaseline, zeroComparable,
                        recoveryBaseline, recoveryComparable))
                .toList();
        return new OcVectorSearchOutcome(finalized, timedOut, budgetExhausted,
                budget.consumed(), metrics.budgetTruncations(), metrics.alternativesCapHits(),
                zeroBaseline, zeroComparable, recoveryBaseline, recoveryComparable);
    }

    /**
     * 无零停转基准时，从候选中查找(0,0)现状可恢复停转态作为A2对照基准。
     *
     * @param candidates   全部安全候选
     * @param zeroBaseline A1零停转基准；存在时A2不生效
     * @return A2对照基准；不适用时返回null
     */
    private SafeCandidate findRecoveryBaseline(List<SafeCandidate> candidates,
                                               SafeCandidate zeroBaseline) {
        if (zeroBaseline != null) {
            return null;
        }
        return candidates.stream()
                .filter(candidate -> candidate.vector().totalCount() == 0)
                .filter(candidate -> candidate.pauseTier()
                        == SafeCandidate.PauseTier.WITHIN_BALANCED
                        || candidate.pauseTier() == SafeCandidate.PauseTier.WITHIN_PROFIT)
                .findFirst()
                .orElse(null);
    }

    /**
     * 判断基准候选是否具备完整比较条件：证据可用、既有义务延迟可证明且保证释放存在。
     *
     * @param baseline 基准候选
     * @return 可比较时返回true
     */
    private boolean isComparableBaseline(SafeCandidate baseline) {
        return baseline != null && baseline.timelineValue() != null
                && baseline.valueEvidenceLevel() != OcValueEvidence.Level.INSUFFICIENT
                && baseline.timelineValue().evidenceLevel() != OcValueEvidence.Level.INSUFFICIENT
                && baseline.timelineValue().existingObligationDelay()
                .compareTo(OcTimelineValueSummary.UNPROVEN_OBLIGATION_DELAY) != 0
                && baseline.timelineValue().guaranteedReleaseAt() != null;
    }

    /**
     * 阶段二重判单个候选的资格。A1以零停转基准比较，均衡档允许基线延迟加6小时，
     * 收益档允许基线延迟加12小时；A2以现状可恢复停转态为对照基准，要求不恶化现状延迟。
     *
     * @param candidate          阶段一候选
     * @param zeroBaseline       A1零停转基准；不存在时为null
     * @param zeroComparable     A1基准是否完整可比较
     * @param recoveryBaseline   A2现状可恢复停转对照基准；不适用时为null
     * @param recoveryComparable A2对照基准是否完整可比较
     * @return 阶段二候选
     */
    private SafeCandidate finalizeCandidate(SafeCandidate candidate,
                                            SafeCandidate zeroBaseline,
                                            boolean zeroComparable,
                                            SafeCandidate recoveryBaseline,
                                            boolean recoveryComparable) {
        boolean recoveryActive = zeroBaseline == null && recoveryBaseline != null;
        if (candidate.pauseTier() == SafeCandidate.PauseTier.WITHIN_PROFIT) {
            return finalizeProfitCandidate(candidate, zeroBaseline, zeroComparable,
                    recoveryBaseline, recoveryComparable, recoveryActive);
        }
        if (candidate.pauseTier() == SafeCandidate.PauseTier.WITHIN_BALANCED) {
            if (recoveryActive) {
                return finalizeRecoveryBalancedCandidate(candidate, recoveryBaseline,
                        recoveryComparable);
            }
            return finalizeBalancedCandidate(candidate, zeroBaseline, zeroComparable);
        }
        return candidate;
    }

    /**
     * 重判收益级停转候选资格：严格更优必须相对完整可比较的有效对照基准成立。
     *
     * @param candidate          阶段一候选
     * @param zeroBaseline       A1零停转基准
     * @param zeroComparable     A1基准是否完整可比较
     * @param recoveryBaseline   A2现状可恢复停转对照基准
     * @param recoveryComparable A2对照基准是否完整可比较
     * @param recoveryActive     当前是否处于A2口径
     * @return 阶段二候选
     */
    private SafeCandidate finalizeProfitCandidate(SafeCandidate candidate,
                                                  SafeCandidate zeroBaseline,
                                                  boolean zeroComparable,
                                                  SafeCandidate recoveryBaseline,
                                                  boolean recoveryComparable,
                                                  boolean recoveryActive) {
        boolean comparable = recoveryActive ? recoveryComparable : zeroComparable;
        SafeCandidate baseline = recoveryActive ? recoveryBaseline : zeroBaseline;
        Duration allowance = recoveryActive ? Duration.ZERO
                : OcTimelinePolicy.PROFIT_MAX_NEW_PAUSE;
        boolean strictlyBetter = comparable && baseline != null
                && VALUE_COMPARATOR.isStrictlyBetterWithDelayAllowance(candidate, baseline,
                allowance);
        return new SafeCandidate(candidate.vector(), candidate.pauseTier(),
                candidate.timelineValue(), candidate.anchorCount(),
                candidate.valueEvidenceLevel(), comparable, strictlyBetter, false);
    }

    /**
     * 重判A1均衡级停转候选资格：允许既有义务延迟相对零停转基准增加不超过6小时。
     *
     * @param candidate      阶段一候选
     * @param zeroBaseline   A1零停转基准
     * @param zeroComparable A1基准是否完整可比较
     * @return 阶段二候选
     */
    private SafeCandidate finalizeBalancedCandidate(SafeCandidate candidate,
                                                    SafeCandidate zeroBaseline,
                                                    boolean zeroComparable) {
        boolean eligible = zeroComparable && zeroBaseline != null
                && VALUE_COMPARATOR.isEligibleForBalancedPause(candidate, zeroBaseline,
                OcTimelinePolicy.BALANCED_MAX_NEW_PAUSE);
        return new SafeCandidate(candidate.vector(), candidate.pauseTier(),
                candidate.timelineValue(), candidate.anchorCount(),
                candidate.valueEvidenceLevel(), candidate.zeroPauseBaselineComparable(),
                candidate.pauseCandidateStrictlyBetterThanBaseline(), eligible);
    }

    /**
     * 重判A2均衡级停转候选资格：相对(0,0)现状可恢复停转态比较且不恶化现状延迟。
     *
     * @param candidate          阶段一候选
     * @param recoveryBaseline   A2现状可恢复停转对照基准
     * @param recoveryComparable A2对照基准是否完整可比较
     * @return 阶段二候选
     */
    private SafeCandidate finalizeRecoveryBalancedCandidate(SafeCandidate candidate,
                                                            SafeCandidate recoveryBaseline,
                                                            boolean recoveryComparable) {
        boolean strictlyBetter = recoveryComparable && VALUE_COMPARATOR
                .isStrictlyBetterWithDelayAllowance(candidate, recoveryBaseline, Duration.ZERO);
        boolean eligible = recoveryComparable && VALUE_COMPARATOR
                .isEligibleForBalancedPause(candidate, recoveryBaseline, Duration.ZERO);
        return new SafeCandidate(candidate.vector(), candidate.pauseTier(),
                candidate.timelineValue(), candidate.anchorCount(),
                candidate.valueEvidenceLevel(), recoveryComparable, strictlyBetter, eligible);
    }

    /**
     * 搜索过程中的可变状态：共享评估上下文、已收集安全候选与全局停止标记。
     */
    private static final class SearchContext {
        private final EvaluationRun run;
        private final Map<OcRefreshVector, SafeCandidate> safe = new LinkedHashMap<>();
        private boolean timedOut;
        private boolean budgetStopped;
        private boolean baselineReady;

        /**
         * 创建搜索上下文。
         *
         * @param run 共享评估上下文
         */
        private SearchContext(EvaluationRun run) {
            this.run = run;
        }

        /**
         * 记录已证明安全的候选，同一向量只保留首次结果。
         *
         * @param vector    刷新向量
         * @param candidate 安全候选
         */
        private void data(OcRefreshVector vector, SafeCandidate candidate) {
            safe.putIfAbsent(vector, candidate);
        }

        /**
         * 判断搜索是否因超时或预算终止。
         *
         * @return 已终止时返回true
         */
        private boolean stopped() {
            return timedOut || budgetStopped;
        }
    }

    /**
     * 单次前沿探测结果。
     */
    private enum ProbeResult {
        /**
         * 当前档位可行。
         */
        FEASIBLE,
        /**
         * 当前档位不可行。
         */
        INFEASIBLE,
        /**
         * 达到时间预算，终止搜索。
         */
        STOP_TIMEOUT,
        /**
         * 达到组合或展开预算，终止搜索。
         */
        STOP_BUDGET
    }

    /**
     * 确定性组合评估预算。按评估次数截断，保证同一快照重复求解结果一致。
     */
    static final class CombinationBudget {
        private int remaining;
        private int consumed;

        private CombinationBudget(int maxEvaluations) {
            this.remaining = maxEvaluations;
        }

        /**
         * 尝试消费一次组合评估预算。
         *
         * @return 仍有预算时返回true
         */
        boolean tryConsume() {
            if (remaining <= 0) {
                return false;
            }
            remaining--;
            consumed++;
            return true;
        }

        /**
         * 判断预算是否已耗尽。
         *
         * @return 剩余预算不大于零时返回true
         */
        boolean exhausted() {
            return remaining <= 0;
        }

        /**
         * 获取已消费的组合评估预算次数。
         *
         * @return 已消费次数
         */
        int consumed() {
            return consumed;
        }
    }
}
