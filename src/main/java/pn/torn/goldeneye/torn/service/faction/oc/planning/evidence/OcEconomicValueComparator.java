package pn.torn.goldeneye.torn.service.faction.oc.planning.evidence;

import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshSafetyResult.SafeCandidate;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcTimelineValueSummary;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcValueEvidence;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 候选时间线经济价值比较器。只能在硬安全与完整时间线可行之后使用，固定比较顺序：
 * 金额可用的全局值（或第三层业务先验）→ 可避免过期 → 已有人/链延迟 →
 * 实际增量人天 → 保证释放 → 稳定tie-break。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
public class OcEconomicValueComparator {

    /**
     * 比较两个已证明安全候选的时间线价值顺序，返回负数表示left更优。
     *
     * @param left  左候选时间线价值摘要
     * @param right 右候选时间线价值摘要
     * @return 左候选更优时返回负数；完全不可区分时返回0
     */
    public int compareTimelineValue(OcTimelineValueSummary left,
                                    OcTimelineValueSummary right) {
        int valueResult = compareMonetaryOrPrior(left, right);
        if (valueResult != 0) {
            return valueResult;
        }
        int expiryResult = Boolean.compare(right.avoidableExpiryPressure(),
                left.avoidableExpiryPressure());
        if (expiryResult != 0) {
            return expiryResult;
        }
        int delayResult = left.existingObligationDelay().compareTo(
                right.existingObligationDelay());
        if (delayResult != 0) {
            return delayResult;
        }
        int memberDayResult = Integer.compare(left.actualIncrementalMemberDays(),
                right.actualIncrementalMemberDays());
        if (memberDayResult != 0) {
            return memberDayResult;
        }
        return compareRelease(left.guaranteedReleaseAt(), right.guaranteedReleaseAt());
    }

    /**
     * 兼容旧测试/旧比较路径：按金额、单位人天和释放时间比较。
     *
     * @param leftValue       左候选窗口总价值
     * @param leftMemberDays  左候选增量人天
     * @param leftReleaseAt   左候选最早释放时间
     * @param rightValue      右候选窗口总价值
     * @param rightMemberDays 右候选增量人天
     * @param rightReleaseAt  右候选最早释放时间
     * @return 左候选更优时返回负数
     */
    public int compare(BigDecimal leftValue, int leftMemberDays,
                       java.time.LocalDateTime leftReleaseAt,
                       BigDecimal rightValue, int rightMemberDays,
                       java.time.LocalDateTime rightReleaseAt) {
        int valueResult = compareValues(leftValue, rightValue);
        if (valueResult != 0) {
            return valueResult;
        }
        if (leftValue != null && rightValue != null
                && leftMemberDays > 0 && rightMemberDays > 0) {
            BigDecimal leftPerDay = leftValue.divide(BigDecimal.valueOf(leftMemberDays),
                    java.math.MathContext.DECIMAL64);
            BigDecimal rightPerDay = rightValue.divide(BigDecimal.valueOf(rightMemberDays),
                    java.math.MathContext.DECIMAL64);
            int perDayResult = rightPerDay.compareTo(leftPerDay);
            if (perDayResult != 0) {
                return perDayResult;
            }
        }
        return compareRelease(leftReleaseAt, rightReleaseAt);
    }

    /**
     * 比较两个金额的全局价值。
     *
     * @param leftValue  左候选价值
     * @param rightValue 右候选价值
     * @return 左候选更优时返回负数；任一金额缺失时返回0
     */
    public int compareValues(BigDecimal leftValue, BigDecimal rightValue) {
        if (leftValue == null || rightValue == null) {
            return 0;
        }
        return rightValue.compareTo(leftValue);
    }

    /**
     * 判断收益级停转候选是否严格优于全局零停转基准。
     * 所有最低改进门禁必须先于金额或先验排序执行。
     *
     * @param candidate 收益级停转候选
     * @param baseline  全局零停转基准候选
     * @return 严格更优时返回true
     */
    public boolean isStrictlyBetterThanZeroPauseBaseline(SafeCandidate candidate,
                                                         SafeCandidate baseline) {
        if (candidate == null || baseline == null
                || baseline.pauseTier() != SafeCandidate.PauseTier.ZERO_PAUSE) {
            return false;
        }
        return isStrictlyBetterWithDelayAllowance(candidate, baseline, Duration.ZERO);
    }

    /**
     * 在给定既有义务额外延迟上限内判断候选是否严格优于对照基准。
     *
     * <p>A1零停转基准按档位允许基线延迟加6小时或12小时；A2现状可恢复停转基准要求不恶化现状延迟，
     * 由调用方传入零额外延迟。共同最低门禁中的既有义务延迟约束按该上限比较，其余证据、过期压力、
     * 锚点与保证释放门禁保持不变。</p>
     *
     * @param candidate         待比较候选
     * @param baseline          对照基准候选
     * @param allowedExtraDelay 允许相对基准额外增加的既有义务延迟
     * @return 候选严格优于基准时返回true
     */
    public boolean isStrictlyBetterWithDelayAllowance(SafeCandidate candidate,
                                                      SafeCandidate baseline,
                                                      Duration allowedExtraDelay) {
        if (candidate == null || baseline == null
                || candidate.timelineValue() == null || baseline.timelineValue() == null) {
            return false;
        }
        OcTimelineValueSummary candidateValue = candidate.timelineValue();
        OcTimelineValueSummary baselineValue = baseline.timelineValue();
        if (!hasSufficientEvidence(candidate, baseline)
                || !passesCommonMinimumGates(candidate, baseline, allowedExtraDelay)) {
            return false;
        }
        if (candidateValue.monetaryValue() != null && baselineValue.monetaryValue() != null) {
            if (!hasStrictUnitMemberDayImprovement(candidateValue, baselineValue)) {
                return false;
            }
        } else if (candidateValue.monetaryValue() != null
                || baselineValue.monetaryValue() != null
                || !priorComparable(candidateValue, baselineValue)) {
            return false;
        }
        return compareTimelineValue(candidateValue, baselineValue) < 0;
    }

    /**
     * 在候选集合中选择全局零停转替代候选。
     * 正向零停转候选优先于零刷新候选；只有不存在正向候选时才使用零刷新保底。
     * 无零停转候选时返回null，调用方必须fail-closed。
     *
     * @param candidates 已证明安全的候选集合
     * @return 最优零停转候选；不存在时为null
     */
    public SafeCandidate bestZeroPauseBaseline(List<SafeCandidate> candidates) {
        if (candidates == null) {
            return null;
        }
        SafeCandidate positive = bestZeroPauseBaseline(candidates, true);
        return positive != null ? positive : bestZeroPauseBaseline(candidates, false);
    }

    private SafeCandidate bestZeroPauseBaseline(List<SafeCandidate> candidates,
                                                boolean positiveOnly) {
        SafeCandidate best = null;
        for (SafeCandidate candidate : candidates) {
            if (candidate.pauseTier() != SafeCandidate.PauseTier.ZERO_PAUSE
                    || candidate.timelineValue() == null
                    || positiveOnly != (candidate.vector().totalCount() > 0)) {
                continue;
            }
            if (best == null || compareBaselineCandidate(candidate, best) < 0) {
                best = candidate;
            }
        }
        return best;
    }

    /**
     * 比较零停转基准候选：完整时间线价值优先，价值不可区分时落到候选级稳定决胜。
     *
     * @param left  左候选
     * @param right 右候选
     * @return 左候选更优时返回负数
     */
    private int compareBaselineCandidate(SafeCandidate left, SafeCandidate right) {
        int valueResult = compareTimelineValue(left.timelineValue(), right.timelineValue());
        if (valueResult != 0) {
            return valueResult;
        }
        return compareStableTieBreak(left, right);
    }

    /**
     * 比较两个安全候选的候选级稳定决胜字段：已证明流动性锚点数量（多者优先）、
     * 普通池刷新次数（多者优先）、高阶池刷新次数（多者优先）。
     * 零停转基准遴选与模式排序器共用该决胜链，避免两处各自维护导致漂移。
     *
     * @param left  左候选
     * @param right 右候选
     * @return 左候选更优时返回负数
     */
    public int compareStableTieBreak(SafeCandidate left, SafeCandidate right) {
        int anchorResult = Integer.compare(right.anchorCount(), left.anchorCount());
        if (anchorResult != 0) {
            return anchorResult;
        }
        int normalResult = Integer.compare(right.vector().normalCount(),
                left.vector().normalCount());
        if (normalResult != 0) {
            return normalResult;
        }
        return Integer.compare(right.vector().highCount(), left.vector().highCount());
    }

    /**
     * 判断均衡级停转候选是否通过相对全局零停转基准的准入。
     *
     * <p>仅接受{@code WITHIN_BALANCED}候选与{@code ZERO_PAUSE}基准；先复用与收益级
     * 相同的共同最低门禁（既有义务不延后、不新增可避免过期、锚点不减少、保证释放
     * 不延后），再要求"业务价值严格提高OR保证完整释放严格提前"至少一项成立。
     * 不适用收益级的单位成员人天严格提高门禁；金额不可比较不会阻断"完整释放
     * 严格提前"这条独立路径，但金额不可比较且释放未严格提前时必须拒绝。</p>
     *
     * @param candidate 均衡级停转候选
     * @param baseline  全局零停转基准候选
     * @return 通过共同最低门禁且价值严格提高或完整释放严格提前时返回true
     */
    public boolean isEligibleForBalancedPause(SafeCandidate candidate, SafeCandidate baseline) {
        if (baseline == null || baseline.pauseTier() != SafeCandidate.PauseTier.ZERO_PAUSE) {
            return false;
        }
        return isEligibleForBalancedPause(candidate, baseline, Duration.ZERO);
    }

    /**
     * 在给定既有义务额外延迟上限内判断候选是否通过均衡准入。
     *
     * <p>A1均衡档允许相对零停转基准增加不超过6小时的既有义务延迟；A2以现状可恢复停转态为基准时
     * 传入零额外延迟，要求不恶化现状延迟。共同最低门禁中的其他条件保持不变。</p>
     *
     * @param candidate         待比较候选
     * @param baseline          对照基准候选
     * @param allowedExtraDelay 允许相对基准额外增加的既有义务延迟
     * @return 通过共同最低门禁且价值严格提高或保证释放严格提前时返回true
     */
    public boolean isEligibleForBalancedPause(SafeCandidate candidate, SafeCandidate baseline,
                                              Duration allowedExtraDelay) {
        if (candidate == null || baseline == null
                || candidate.pauseTier() != SafeCandidate.PauseTier.WITHIN_BALANCED
                || candidate.timelineValue() == null || baseline.timelineValue() == null) {
            return false;
        }
        if (!hasSufficientEvidence(candidate, baseline)
                || !passesCommonMinimumGates(candidate, baseline, allowedExtraDelay)) {
            return false;
        }
        OcTimelineValueSummary candidateValue = candidate.timelineValue();
        OcTimelineValueSummary baselineValue = baseline.timelineValue();
        boolean valueStrictlyImproved = hasStrictValueImprovement(candidateValue, baselineValue);
        boolean releaseStrictlyEarlier = candidateValue.guaranteedReleaseAt()
                .isBefore(baselineValue.guaranteedReleaseAt());
        return valueStrictlyImproved || releaseStrictlyEarlier;
    }

    /**
     * 判断均衡准入中的业务价值是否严格提高：双方金额均可用时按金额严格大于；
     * 双方金额均缺失且先验完整可比时按固定先验顺序严格更优；其余情况均为否。
     *
     * @param candidateValue 候选时间线价值摘要
     * @param baselineValue  基准时间线价值摘要
     * @return 价值严格提高时返回true
     */
    private boolean hasStrictValueImprovement(OcTimelineValueSummary candidateValue,
                                              OcTimelineValueSummary baselineValue) {
        if (candidateValue.monetaryValue() != null && baselineValue.monetaryValue() != null) {
            return candidateValue.monetaryValue().compareTo(baselineValue.monetaryValue()) > 0;
        }
        if (candidateValue.monetaryValue() == null && baselineValue.monetaryValue() == null
                && priorComparable(candidateValue, baselineValue)) {
            return compareTimelineValue(candidateValue, baselineValue) < 0;
        }
        return false;
    }

    private boolean hasSufficientEvidence(SafeCandidate candidate, SafeCandidate baseline) {
        return candidate.valueEvidenceLevel() != OcValueEvidence.Level.INSUFFICIENT
                && baseline.valueEvidenceLevel() != OcValueEvidence.Level.INSUFFICIENT
                && candidate.timelineValue().evidenceLevel() != OcValueEvidence.Level.INSUFFICIENT
                && baseline.timelineValue().evidenceLevel() != OcValueEvidence.Level.INSUFFICIENT;
    }

    /**
     * 收益级与均衡级候选共用的最低改进门禁：双方既有义务延迟可证明且候选不延后、
     * 基准无可避免过期时候选不得新增、候选锚点不减少、双方保证释放齐备且候选不延后。
     * 该校验只表达共同最低前提，不是任何模式的价值结论。
     *
     * @param candidate         停转候选
     * @param baseline          对照基准候选
     * @param allowedExtraDelay 允许相对基准额外增加的既有义务延迟
     * @return 全部共同最低门禁满足时返回true
     */
    private boolean passesCommonMinimumGates(SafeCandidate candidate,
                                             SafeCandidate baseline,
                                             Duration allowedExtraDelay) {
        OcTimelineValueSummary candidateValue = candidate.timelineValue();
        OcTimelineValueSummary baselineValue = baseline.timelineValue();
        Duration extraDelay = allowedExtraDelay == null ? Duration.ZERO : allowedExtraDelay;
        if (candidateValue.hasUnprovableExistingObligationDelay()
                || baselineValue.hasUnprovableExistingObligationDelay()
                || candidateValue.existingObligationDelay().compareTo(
                baselineValue.existingObligationDelay().plus(extraDelay)) > 0) {
            return false;
        }
        if (!baselineValue.avoidableExpiryPressure() && candidateValue.avoidableExpiryPressure()) {
            return false;
        }
        if (candidate.anchorCount() < baseline.anchorCount()) {
            return false;
        }
        return candidateValue.guaranteedReleaseAt() != null
                && baselineValue.guaranteedReleaseAt() != null
                && !candidateValue.guaranteedReleaseAt().isAfter(
                baselineValue.guaranteedReleaseAt());
    }

    private boolean hasStrictUnitMemberDayImprovement(OcTimelineValueSummary candidate,
                                                      OcTimelineValueSummary baseline) {
        if (candidate.actualIncrementalMemberDays() <= 0
                || baseline.actualIncrementalMemberDays() <= 0) {
            return false;
        }
        BigDecimal candidateUnitValue = candidate.monetaryValue().divide(
                BigDecimal.valueOf(candidate.actualIncrementalMemberDays()), MathContext.DECIMAL64);
        BigDecimal baselineUnitValue = baseline.monetaryValue().divide(
                BigDecimal.valueOf(baseline.actualIncrementalMemberDays()), MathContext.DECIMAL64);
        return candidateUnitValue.compareTo(baselineUnitValue) > 0;
    }

    /**
     * 比较金额价值或第三层业务先验。金额均可用时比较金额；金额缺失时切换到
     * 等级、完整链总需人数、链节点数先验元组，金额为null不得直接降为不可比较。
     *
     * @param left  左候选摘要
     * @param right 右候选摘要
     * @return 左侧更优时返回负数；金额或先验仍不可区分时返回0
     */
    private int compareMonetaryOrPrior(OcTimelineValueSummary left,
                                       OcTimelineValueSummary right) {
        if (left.monetaryValue() != null && right.monetaryValue() != null) {
            return right.monetaryValue().compareTo(left.monetaryValue());
        }
        if (left.monetaryValue() == null && right.monetaryValue() == null) {
            return comparePrior(left, right);
        }
        return 0;
    }

    /**
     * 比较第三层业务先验元组：最高等级（高优）、完整链总需人数（高优）、
     * 链节点数（高优）、实际增量人天（低优）、保证释放时间（早优）。
     *
     * @param left  左候选摘要
     * @param right 右候选摘要
     * @return 左侧更优时返回负数；仍不可区分时返回0
     */
    private int comparePrior(OcTimelineValueSummary left,
                             OcTimelineValueSummary right) {
        int rank = Integer.compare(right.highestRank(), left.highestRank());
        if (rank != 0) {
            return rank;
        }
        int members = Integer.compare(right.totalRequiredMembers(),
                left.totalRequiredMembers());
        if (members != 0) {
            return members;
        }
        int nodes = Integer.compare(right.chainNodeCount(), left.chainNodeCount());
        if (nodes != 0) {
            return nodes;
        }
        int days = Integer.compare(left.actualIncrementalMemberDays(),
                right.actualIncrementalMemberDays());
        if (days != 0) {
            return days;
        }
        return compareRelease(left.guaranteedReleaseAt(), right.guaranteedReleaseAt());
    }

    /**
     * 判断两个金额缺失摘要的第三层先验是否可比较。
     *
     * @param left  左候选摘要
     * @param right 右候选摘要
     * @return 任一关键先验字段缺失时返回false
     */
    private boolean priorComparable(OcTimelineValueSummary left,
                                    OcTimelineValueSummary right) {
        return left.highestRank() > 0 && right.highestRank() > 0
                && left.totalRequiredMembers() > 0 && right.totalRequiredMembers() > 0
                && left.chainNodeCount() > 0 && right.chainNodeCount() > 0
                && left.actualIncrementalMemberDays() > 0
                && right.actualIncrementalMemberDays() > 0
                && left.guaranteedReleaseAt() != null
                && right.guaranteedReleaseAt() != null;
    }

    /**
     * 比较两个保证释放时间，更早者更优。
     *
     * @param leftReleaseAt  左候选保证释放时间
     * @param rightReleaseAt 右候选保证释放时间
     * @return 左侧更早时返回负数；任一缺失时返回0
     */
    public int compareRelease(LocalDateTime leftReleaseAt,
                              LocalDateTime rightReleaseAt) {
        if (leftReleaseAt == null || rightReleaseAt == null) {
            return 0;
        }
        return leftReleaseAt.compareTo(rightReleaseAt);
    }
}
