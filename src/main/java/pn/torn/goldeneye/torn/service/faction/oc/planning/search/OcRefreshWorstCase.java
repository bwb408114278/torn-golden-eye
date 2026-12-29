package pn.torn.goldeneye.torn.service.faction.oc.planning.search;

import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshSafetyResult.SafeCandidate;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshVector;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcTimelineEvent;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcTimelineValueSummary;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcValueEvidence;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineEventScheduler.CandidateRoot;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineEventScheduler.SimulationResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 单个刷新向量的最坏情况聚合器。跨代表组合取最严格停转层级、最弱静态证据、
 * 最小金额、最大人天、最大停转与延迟、最晚保证释放和最小锚点数。
 * 金额缺失使用显式标记记录，任一组合缺少金额时整体金额为null，不受组合聚合顺序影响。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
final class OcRefreshWorstCase {
    private SafeCandidate.PauseTier tier = SafeCandidate.PauseTier.ZERO_PAUSE;
    private BigDecimal worstValue;
    private boolean anyMissingValue;
    private int worstMemberDays;
    private Duration worstActualNewPause = Duration.ZERO;
    private Duration worstExistingDelay = Duration.ZERO;
    private boolean anyAvoidableExpiry;
    private LocalDateTime latestEarliestRelease;
    private boolean anyReleaseMissing;
    private int minAnchorCount = Integer.MAX_VALUE;
    private OcValueEvidence.Level level = OcValueEvidence.Level.OBSERVED_REWARD;
    private int highestRank;
    private int totalMembers;
    private int nodeCount;

    /**
     * 归并单个代表组合的可行模拟结果。
     *
     * @param result             当前组合模拟结果
     * @param roots              组合根义务
     * @param evidenceByTemplate 按模板键索引的价值证据
     * @param tier               当前组合满足的最严格停转档位
     */
    void merge(SimulationResult result, List<CandidateRoot> roots,
               Map<String, OcValueEvidence> evidenceByTemplate,
               SafeCandidate.PauseTier tier) {
        this.tier = maxTier(this.tier, tier);
        OcValueEvidence staticEvidence = combinationEvidence(roots, evidenceByTemplate);
        OcTimelineValueSummary summary = mergeSummary(result.timelineValue(), staticEvidence);
        mergeValue(summary);
        mergeRelease(earliestCompletion(result.events()));
        minAnchorCount = Math.min(minAnchorCount, result.liquidityProof().anchors().size());
        level = weakerLevel(level, staticEvidence.level());
    }

    /**
     * 将最坏聚合结果转换为安全候选评估结果。
     *
     * @param vector 待评估刷新向量
     * @return 安全评估结果
     */
    VectorEvaluation toEvaluation(OcRefreshVector vector) {
        int anchorCount = minAnchorCount == Integer.MAX_VALUE ? 0 : minAnchorCount;
        LocalDateTime guaranteedRelease = anyReleaseMissing ? null : latestEarliestRelease;
        BigDecimal effectiveValue = anyMissingValue ? null : worstValue;
        OcTimelineValueSummary summary = new OcTimelineValueSummary(effectiveValue,
                worstMemberDays, worstActualNewPause, worstExistingDelay,
                anyAvoidableExpiry, guaranteedRelease, highestRank, totalMembers,
                nodeCount, level);
        boolean pauseComparable = tier != SafeCandidate.PauseTier.WITHIN_PROFIT;
        return new VectorEvaluation(VectorEvaluation.Status.SAFE,
                new SafeCandidate(vector, tier, summary, anchorCount, level,
                        pauseComparable, pauseComparable, false));
    }

    /**
     * 归并单个组合的时间线价值摘要：金额取最小，人天、停转和延迟取最大，
     * 可避免过期取逻辑或，先验字段取最强边界。
     *
     * @param summary 单个组合的时间线价值摘要
     */
    private void mergeValue(OcTimelineValueSummary summary) {
        BigDecimal value = summary.monetaryValue();
        if (value == null) {
            anyMissingValue = true;
        } else if (worstValue == null || value.compareTo(worstValue) < 0) {
            worstValue = value;
        }
        worstMemberDays = Math.max(worstMemberDays,
                summary.actualIncrementalMemberDays());
        if (summary.actualNewPause().compareTo(worstActualNewPause) > 0) {
            worstActualNewPause = summary.actualNewPause();
        }
        if (summary.existingObligationDelay().compareTo(worstExistingDelay) > 0) {
            worstExistingDelay = summary.existingObligationDelay();
        }
        anyAvoidableExpiry |= summary.avoidableExpiryPressure();
        highestRank = Math.max(highestRank, summary.highestRank());
        totalMembers = Math.max(totalMembers, summary.totalRequiredMembers());
        nodeCount = Math.max(nodeCount, summary.chainNodeCount());
    }

    /**
     * 归并单个组合的最早完整释放时间；任一组合无释放事件时整体置为null。
     *
     * @param completion 单个组合的最早完整释放时间；无释放事件时为null
     */
    private void mergeRelease(LocalDateTime completion) {
        if (completion == null) {
            anyReleaseMissing = true;
            return;
        }
        if (latestEarliestRelease == null || completion.isAfter(latestEarliestRelease)) {
            latestEarliestRelease = completion;
        }
    }

    /**
     * 用静态证据覆盖模拟摘要中的金额与先验字段，保留实际人天、实际停转、
     * 既有延迟、可避免过期和保证释放等模拟事实。
     *
     * @param actual         模拟实际时间线价值摘要；缺失时取空摘要
     * @param staticEvidence 组合静态价值证据
     * @return 合并后的时间线价值摘要
     */
    private OcTimelineValueSummary mergeSummary(OcTimelineValueSummary actual,
                                                OcValueEvidence staticEvidence) {
        if (actual == null) {
            actual = OcTimelineValueSummary.empty();
        }
        return new OcTimelineValueSummary(
                staticEvidence.totalValue(),
                actual.actualIncrementalMemberDays(),
                actual.actualNewPause(),
                actual.existingObligationDelay(),
                actual.avoidableExpiryPressure(),
                actual.guaranteedReleaseAt(),
                staticEvidence.highestRank(),
                staticEvidence.totalRequiredMembers(),
                staticEvidence.chainNodeCount(),
                staticEvidence.level());
    }

    /**
     * 计算事件流中的最早完整释放时间。
     *
     * @param events 模拟产生的事件
     * @return 最早完整释放时间；无完整释放事件时返回null
     */
    private LocalDateTime earliestCompletion(List<OcTimelineEvent> events) {
        return events.stream()
                .filter(event -> event.type() == OcTimelineEvent.EventType.COMPLETION_RELEASE)
                .map(OcTimelineEvent::eventTime)
                .min(LocalDateTime::compareTo)
                .orElse(null);
    }

    /**
     * 聚合组合内全部根义务的静态价值证据：金额求和，层级取最弱，
     * 先验等级取最大，人数与节点数取加和。
     *
     * @param roots              组合根义务
     * @param evidenceByTemplate 按模板键索引的价值证据
     * @return 组合静态价值证据
     */
    private OcValueEvidence combinationEvidence(List<CandidateRoot> roots,
                                                Map<String, OcValueEvidence> evidenceByTemplate) {
        if (roots.isEmpty()) {
            return new OcValueEvidence(OcValueEvidence.Level.OBSERVED_REWARD, BigDecimal.ZERO,
                    0, null, true, 0, 0, 1);
        }
        BigDecimal totalValue = BigDecimal.ZERO;
        int memberDays = 0;
        int combinedHighestRank = 0;
        int combinedTotalMembers = 0;
        int combinedNodeCount = 0;
        OcValueEvidence.Level combinedLevel = OcValueEvidence.Level.OBSERVED_REWARD;
        boolean allValued = true;
        for (CandidateRoot root : roots) {
            OcValueEvidence evidence = evidence(evidenceByTemplate, root);
            if (evidence == null) {
                evidence = new OcValueEvidence(OcValueEvidence.Level.INSUFFICIENT, null,
                        0, null, false, 0, 0, 1);
            }
            combinedLevel = weakerLevel(combinedLevel, evidence.level());
            combinedHighestRank = Math.max(combinedHighestRank, evidence.highestRank());
            combinedTotalMembers += evidence.totalRequiredMembers();
            combinedNodeCount += evidence.chainNodeCount();
            memberDays += evidence.incrementalMemberDays();
            if (evidence.totalValue() == null) {
                allValued = false;
            } else {
                totalValue = totalValue.add(evidence.totalValue());
            }
        }
        return new OcValueEvidence(combinedLevel, allValued ? totalValue : null, memberDays, null,
                !roots.isEmpty() && combinedLevel != OcValueEvidence.Level.INSUFFICIENT,
                combinedHighestRank, combinedTotalMembers, combinedNodeCount);
    }

    /**
     * 查找单个根义务的静态价值证据。
     *
     * @param evidenceByTemplate 按模板键索引的价值证据
     * @param root               候选根义务
     * @return 普通模板使用本体键；高阶链使用chain前缀键；查无时返回null
     */
    private OcValueEvidence evidence(Map<String, OcValueEvidence> evidenceByTemplate,
                                     CandidateRoot root) {
        String ocKey = root.obligation().demand().rank() + ":"
                + root.obligation().demand().ocName();
        return root.successors().isEmpty()
                ? evidenceByTemplate.get(ocKey)
                : evidenceByTemplate.get("chain:" + ocKey);
    }

    /**
     * 取两个证据层级中较弱者。
     *
     * @param left  左证据层级
     * @param right 右证据层级
     * @return 较弱层级
     */
    private OcValueEvidence.Level weakerLevel(OcValueEvidence.Level left,
                                              OcValueEvidence.Level right) {
        return left.compareTo(right) >= 0 ? left : right;
    }

    /**
     * 取两个停转层级中更严格者。
     *
     * @param current 当前最严格层级
     * @param tier    待比较层级
     * @return 更严格层级
     */
    private SafeCandidate.PauseTier maxTier(SafeCandidate.PauseTier current,
                                            SafeCandidate.PauseTier tier) {
        return tier.compareTo(current) > 0 ? tier : current;
    }
}
