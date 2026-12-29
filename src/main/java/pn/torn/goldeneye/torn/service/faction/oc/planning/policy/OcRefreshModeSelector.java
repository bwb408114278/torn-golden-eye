package pn.torn.goldeneye.torn.service.faction.oc.planning.policy;

import org.springframework.stereotype.Component;
import pn.torn.goldeneye.torn.model.faction.crime.planning.*;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshSafetyResult.SafeCandidate;
import pn.torn.goldeneye.torn.service.faction.oc.planning.evidence.OcEconomicValueComparator;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 从同一批已证明安全且已评分的候选向量中按模式选择刷新指令。
 *
 * <p>不再使用25/50/100容量比例缩放；模式差异来自停转容忍、流动性余量和价值目标。
 * 已证明至少存在一个安全刷新向量时，不会因旧百分比取整返回0。
 * 收益模式的资格判定需要完整候选集合：收益级停转须严格优于集合内的
 * 零新增停转替代时间线，PRIOR_ONLY先验须相对替代候选可稳定区分。</p>
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.07.17
 */
@Component
public class OcRefreshModeSelector {
    private final OcEconomicValueComparator valueComparator = new OcEconomicValueComparator();

    /**
     * 选择指定模式的安全刷新向量。
     *
     * @param safety 时间线求解结果
     * @param mode   刷新策略模式
     * @return 满足模式停转政策的最优已证明安全向量；无安全候选时为零向量
     */
    public OcRefreshVector select(OcRefreshSafetyResult safety, OcPlanMode mode) {
        return selectCandidate(safety, mode).map(SafeCandidate::vector)
                .orElse(new OcRefreshVector(0, 0));
    }

    /**
     * 选择指定模式的安全候选，含停转层级和评分信息。
     *
     * @param safety 时间线求解结果
     * @param mode   刷新策略模式
     * @return 满足模式停转政策的最优候选；无安全候选时为空
     */
    public Optional<SafeCandidate> selectCandidate(OcRefreshSafetyResult safety,
                                                   OcPlanMode mode) {
        if (isHardBlocked(safety)) {
            return Optional.empty();
        }
        List<SafeCandidate> candidates = safety.candidates();
        BaselineContext baseline = new BaselineContext(safety.zeroPauseBaseline(),
                safety.baselineComparable(), safety.recoveryBaseline(),
                safety.recoveryBaselineComparable());
        List<SafeCandidate> eligible = candidates.stream()
                .filter(candidate -> withinPausePolicy(candidate, mode, candidates, baseline))
                .toList();
        return eligible.stream().max(comparator(mode));
    }

    /**
     * 判断求解结果是否被硬性阻断：配置无效、已证明不可行、卡死或硬义务风险。
     *
     * @param safety 时间线求解结果
     * @return 存在硬阻断时返回true
     */
    private boolean isHardBlocked(OcRefreshSafetyResult safety) {
        return safety.assessment().riskFlags().contains(OcRiskFlagEnum.DEADLOCK_RISK)
                || safety.assessment().riskFlags().contains(OcRiskFlagEnum.HARD_OBLIGATION_AT_RISK)
                || safety.assessment().proofStatus() == OcProofStatusEnum.PROVEN_INFEASIBLE;
    }

    /**
     * 判断候选是否满足指定模式的选择前提。
     *
     * <p>保守严守零停转；均衡允许零停转及通过均衡准入的均衡级停转；收益允许零停转、
     * 均衡级与通过收益准入的收益级停转。A2口径下不存在零停转基准时，均衡与收益以(0,0)
     * 现状可恢复停转态为对照基准，零向量仍作为无合格正向量时的保底。</p>
     *
     * @param candidate  安全候选
     * @param mode       刷新策略模式
     * @param candidates 本次求解的完整安全候选集合
     * @param baseline   有效对照基准上下文
     * @return 满足政策时返回true
     */
    private boolean withinPausePolicy(SafeCandidate candidate, OcPlanMode mode,
                                      List<SafeCandidate> candidates,
                                      BaselineContext baseline) {
        return switch (mode) {
            case CONSERVATIVE -> candidate.pauseTier() == SafeCandidate.PauseTier.ZERO_PAUSE;
            case BALANCED -> withinBalancedPolicy(candidate, baseline);
            case PROFIT -> withinProfitPolicy(candidate, candidates, baseline);
        };
    }

    /**
     * 判断候选是否满足均衡模式选点前提：零停转直接允许；A2现状可恢复停转下零向量作为保底；
     * 均衡级停转须通过阶段二均衡准入。
     *
     * @param candidate 安全候选
     * @param baseline  有效对照基准上下文
     * @return 满足均衡模式前提时返回true
     */
    private boolean withinBalancedPolicy(SafeCandidate candidate, BaselineContext baseline) {
        if (candidate.pauseTier() == SafeCandidate.PauseTier.ZERO_PAUSE) {
            return true;
        }
        if (candidate.vector().totalCount() == 0 && baseline.recoveryBaseline() != null) {
            return true;
        }
        return candidate.pauseTier() == SafeCandidate.PauseTier.WITHIN_BALANCED
                && candidate.balancedPauseCandidateEligible();
    }

    /**
     * 判断候选是否满足收益模式选点前提。
     *
     * <p>零向量不受价值证据限制；正向量要求证据层级可用。A1收益级停转须严格优于零停转基准；
     * A2以(0,0)现状可恢复停转态为对照基准，正向量须不恶化现状延迟且通过收益准入。
     * 零停转或A1均衡级停转候选在PRIOR_ONLY先验可区分时允许参与收益模式选点。</p>
     *
     * @param candidate  安全候选
     * @param candidates 本次求解的完整安全候选集合
     * @param baseline   有效对照基准上下文
     * @return 满足收益模式前提时返回true
     */
    private boolean withinProfitPolicy(SafeCandidate candidate, List<SafeCandidate> candidates,
                                       BaselineContext baseline) {
        if (candidate.vector().totalCount() == 0) {
            return true;
        }
        if (!hasCompleteValueEvidence(candidate)) {
            return false;
        }
        if (candidate.pauseTier() == SafeCandidate.PauseTier.WITHIN_PROFIT) {
            return profitPauseQualified(candidate, baseline);
        }
        if (candidate.pauseTier() == SafeCandidate.PauseTier.WITHIN_BALANCED
                && baseline.recoveryActive()) {
            return profitPauseQualified(candidate, baseline);
        }
        return hasComparableEvidence(candidate, candidates);
    }

    /**
     * 判断含主动停转的候选是否具备相对有效对照基准的收益准入事实。
     *
     * @param candidate 含主动停转的候选
     * @param baseline  有效对照基准上下文
     * @return 基准完整可比较、证据可用且候选严格优于基准时返回true
     */
    private boolean profitPauseQualified(SafeCandidate candidate, BaselineContext baseline) {
        SafeCandidate reference = baseline.recoveryActive()
                ? baseline.recoveryBaseline() : baseline.zeroBaseline();
        boolean comparable = baseline.recoveryActive()
                ? baseline.recoveryComparable() : baseline.zeroComparable();
        return comparable && hasCompleteValueEvidence(reference)
                && candidate.zeroPauseBaselineComparable()
                && candidate.pauseCandidateStrictlyBetterThanBaseline();
    }

    /**
     * 判断正向候选在含A2现状恢复基准时是否具备与调用模式一致的已证明资格。
     *
     * @param candidate                  待判断的正向候选
     * @param mode                       调用方的刷新策略模式
     * @param candidates                 当前求解结果中的全部候选
     * @param zeroPauseBaseline          阶段二确定的A1零停转基准
     * @param baselineComparable         A1零停转基准是否具备收益比较条件
     * @param recoveryBaseline           A2现状可恢复停转对照基准；不适用时为null
     * @param recoveryBaselineComparable A2对照基准是否完整可比较
     * @return 证据完整且满足当前候选停转层级在指定模式下的资格时返回true
     */
    public boolean isPositiveCandidateProven(SafeCandidate candidate,
                                             OcPlanMode mode,
                                             List<SafeCandidate> candidates,
                                             SafeCandidate zeroPauseBaseline,
                                             boolean baselineComparable,
                                             SafeCandidate recoveryBaseline,
                                             boolean recoveryBaselineComparable) {
        if (candidate == null || candidate.vector().totalCount() <= 0
                || !hasCompleteValueEvidence(candidate)) {
            return false;
        }
        if (!pauseTierAllowedForMode(candidate.pauseTier(), mode)) {
            return false;
        }
        BaselineContext baseline = new BaselineContext(zeroPauseBaseline, baselineComparable,
                recoveryBaseline, recoveryBaselineComparable);
        if (candidate.pauseTier() == SafeCandidate.PauseTier.WITHIN_PROFIT) {
            return profitPauseQualified(candidate, baseline);
        }
        if (candidate.pauseTier() == SafeCandidate.PauseTier.WITHIN_BALANCED) {
            if (mode == OcPlanMode.BALANCED) {
                return candidate.balancedPauseCandidateEligible();
            }
            if (baseline.recoveryActive()) {
                return profitPauseQualified(candidate, baseline);
            }
            return hasComparableEvidence(candidate, candidates);
        }
        return hasComparableEvidence(candidate, candidates);
    }

    /**
     * 判断停转层级是否允许参与指定模式的已证明判断。只表达模式对层级的准入边界，
     * 与实际选择的层级边界保持一致，不包含任何价值或基准比较：保守模式仅零停转
     * 层级，均衡模式零停转加均衡级停转，收益模式全部层级。
     *
     * @param pauseTier 候选停转层级
     * @param mode      调用方的刷新策略模式
     * @return 该层级可参与指定模式的已证明判断时返回true
     */
    private boolean pauseTierAllowedForMode(SafeCandidate.PauseTier pauseTier,
                                            OcPlanMode mode) {
        return switch (mode) {
            case CONSERVATIVE -> pauseTier == SafeCandidate.PauseTier.ZERO_PAUSE;
            case BALANCED -> pauseTier == SafeCandidate.PauseTier.ZERO_PAUSE
                    || pauseTier == SafeCandidate.PauseTier.WITHIN_BALANCED;
            case PROFIT -> true;
        };
    }

    /**
     * 判断正候选证据是否可比较：金额层级必须携带金额；PRIOR_ONLY必须在候选集合
     * 中可稳定区分，即严格优于至少一个其他正向量；INSUFFICIENT不得用于提高建议。
     *
     * @param candidate  安全候选
     * @param candidates 本次求解的完整安全候选集合
     * @return 证据可比较时返回true
     */
    private boolean hasComparableEvidence(SafeCandidate candidate,
                                          List<SafeCandidate> candidates) {
        return switch (candidate.valueEvidenceLevel()) {
            case OBSERVED_REWARD, REWARD_FLOOR -> candidate.timelineValue().monetaryValue() != null;
            case PRIOR_ONLY -> distinguishableAgainstAlternative(candidate, candidates);
            case INSUFFICIENT -> false;
        };
    }

    /**
     * 判断PRIOR_ONLY候选的先验元组是否在候选集合层面可稳定区分：
     * 至少严格优于一个其他正向量。完全相同或无替代比较对象时不可区分，
     * 不得据此提高收益建议。
     *
     * @param candidate  安全候选
     * @param candidates 本次求解的完整安全候选集合
     * @return 存在被候选严格超越的替代正向量时返回true
     */
    private boolean distinguishableAgainstAlternative(SafeCandidate candidate,
                                                      List<SafeCandidate> candidates) {
        return candidates.stream()
                .filter(other -> other != candidate && other.vector().totalCount() > 0)
                .anyMatch(other -> valueComparator.compareTimelineValue(
                        candidate.timelineValue(), other.timelineValue()) < 0);
    }

    /**
     * 判断候选的证据层级是否满足收益模式提高建议的冻结可用等级。
     * PRIOR_ONLY可稳定区分时允许参与收益模式选点。
     *
     * @param candidate 安全候选
     * @return 层级不为INSUFFICIENT时返回true
     */
    private boolean hasUsableEvidenceLevel(SafeCandidate candidate) {
        return candidate.valueEvidenceLevel() != OcValueEvidence.Level.INSUFFICIENT;
    }

    private boolean hasCompleteValueEvidence(SafeCandidate candidate) {
        return candidate != null && hasUsableEvidenceLevel(candidate)
                && candidate.timelineValue() != null
                && candidate.timelineValue().evidenceLevel() != OcValueEvidence.Level.INSUFFICIENT;
    }

    /**
     * 判断收益选点是否存在经济证据不足事实：选中正向量证据层级不可用或PRIOR_ONLY
     * 先验关键字段缺失；或因PRIOR_ONLY不可区分回落零向量。该判定只输出匿名事实，
     * 供最终计划提示经济证据不足，不改变选择结果本身。
     *
     * @param candidates 本次求解的完整安全候选集合
     * @param selected   已选安全候选；未选中时为null
     * @return 存在经济证据不足事实时返回true
     */
    public boolean economicEvidenceInsufficient(List<SafeCandidate> candidates,
                                                SafeCandidate selected) {
        List<SafeCandidate> positive = candidates.stream()
                .filter(candidate -> candidate.vector().totalCount() > 0).toList();
        if (positive.isEmpty()) {
            return false;
        }
        if (selected != null && selected.vector().totalCount() > 0) {
            return insufficientForSelected(selected);
        }
        return positive.stream().allMatch(candidate ->
                candidate.timelineValue() == null
                        || candidate.timelineValue().monetaryValue() == null);
    }

    /**
     * 判断已选中正向量的证据是否可用：层级不可用或PRIOR_ONLY先验关键字段缺失。
     *
     * @param selected 已选安全候选
     * @return 证据不足时返回true
     */
    private boolean insufficientForSelected(SafeCandidate selected) {
        if (selected.valueEvidenceLevel() == OcValueEvidence.Level.INSUFFICIENT
                || selected.timelineValue() == null) {
            return true;
        }
        return selected.valueEvidenceLevel() == OcValueEvidence.Level.PRIOR_ONLY
                && (selected.timelineValue().highestRank() <= 0
                || selected.timelineValue().totalRequiredMembers() <= 0
                || selected.timelineValue().chainNodeCount() <= 0);
    }

    /**
     * 构造指定模式的候选排序器，返回正数表示左候选更优。
     *
     * @param mode 刷新策略模式
     * @return 模式对应的候选排序器
     */
    private Comparator<SafeCandidate> comparator(OcPlanMode mode) {
        return switch (mode) {
            case CONSERVATIVE -> conservativeComparator();
            case BALANCED -> balancedComparator();
            case PROFIT -> profitComparator();
        };
    }

    /**
     * 保守模式：更大已证明联合向量 → 更强流动性余量 → 普通池优先 → 稳定tie-break。
     * 联合向量之外的决胜链复用价值比较器的候选级稳定决胜，取负适配排序器方向。
     *
     * @return 保守模式排序器
     */
    private Comparator<SafeCandidate> conservativeComparator() {
        return (left, right) -> {
            int total = Integer.compare(left.vector().totalCount(),
                    right.vector().totalCount());
            if (total != 0) {
                return total;
            }
            return -valueComparator.compareStableTieBreak(left, right);
        };
    }

    /**
     * 均衡模式：更大已证明联合向量 → 更连续释放 → 普通高阶平衡 → 稳定tie-break。
     *
     * @return 均衡模式排序器
     */
    private Comparator<SafeCandidate> balancedComparator() {
        return (left, right) -> {
            int total = Integer.compare(left.vector().totalCount(),
                    right.vector().totalCount());
            if (total != 0) {
                return total;
            }
            int release = compareEarlierBetter(left.guaranteedEarliestReleaseAt(),
                    right.guaranteedEarliestReleaseAt());
            if (release != 0) {
                return release;
            }
            int anchors = Integer.compare(left.anchorCount(), right.anchorCount());
            if (anchors != 0) {
                return anchors;
            }
            int balance = Integer.compare(
                    Math.abs(right.vector().normalCount() - right.vector().highCount()),
                    Math.abs(left.vector().normalCount() - left.vector().highCount()));
            if (balance != 0) {
                return balance;
            }
            int normal = Integer.compare(left.vector().normalCount(),
                    right.vector().normalCount());
            return normal == 0 ? Integer.compare(left.vector().highCount(), right.vector().highCount()) : normal;
        };
    }

    /**
     * 收益模式：规划窗口全局总价值 → 增量单位成员人天 → 更早释放 → 刷新总数 → 稳定tie-break。
     *
     * @return 收益模式排序器
     */
    private Comparator<SafeCandidate> profitComparator() {
        return (left, right) -> {
            int valueResult = -valueComparator.compareTimelineValue(
                    left.timelineValue(), right.timelineValue());
            if (valueResult != 0) {
                return valueResult;
            }
            int total = Integer.compare(left.vector().totalCount(),
                    right.vector().totalCount());
            if (total != 0) {
                return total;
            }
            return Integer.compare(left.vector().normalCount(),
                    right.vector().normalCount());
        };
    }

    /**
     * 比较两个释放时间，更早者更优。
     *
     * @param left  左候选释放时间
     * @param right 右候选释放时间
     * @return 左候选更早时返回正数；任一缺失时返回0
     */
    private int compareEarlierBetter(LocalDateTime left, LocalDateTime right) {
        if (left == null || right == null) {
            return 0;
        }
        return right.compareTo(left);
    }

    /**
     * 有效对照基准上下文：A1使用最优零停转基准，A2在零停转基准缺失时使用(0,0)现状可恢复停转态。
     *
     * @param zeroBaseline       A1零停转基准；不存在时为null
     * @param zeroComparable     A1零停转基准是否完整可比较
     * @param recoveryBaseline   A2现状可恢复停转对照基准；不适用时为null
     * @param recoveryComparable A2对照基准是否完整可比较
     */
    private record BaselineContext(SafeCandidate zeroBaseline,
                                   boolean zeroComparable,
                                   SafeCandidate recoveryBaseline,
                                   boolean recoveryComparable) {
        /**
         * 判断是否处于A2现状可恢复停转基准口径。
         *
         * @return 零停转基准缺失且存在A2对照基准时返回true
         */
        private boolean recoveryActive() {
            return zeroBaseline == null && recoveryBaseline != null;
        }
    }
}
