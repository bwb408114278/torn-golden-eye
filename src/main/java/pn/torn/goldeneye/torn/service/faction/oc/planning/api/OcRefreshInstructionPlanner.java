package pn.torn.goldeneye.torn.service.faction.oc.planning.api;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import pn.torn.goldeneye.torn.model.faction.crime.planning.*;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshSafetyResult.SafeCandidate;
import pn.torn.goldeneye.torn.service.faction.oc.planning.policy.OcRefreshModeSelector;
import pn.torn.goldeneye.torn.service.faction.oc.planning.search.OcRefreshSafetySolver;
import pn.torn.goldeneye.torn.service.faction.oc.planning.snapshot.OcCurrentOccupancyCalculator;
import pn.torn.goldeneye.torn.service.faction.oc.planning.snapshot.OcRefreshSafetyRequestFactory;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcReplanWindowCalculator;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelinePolicy;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 基于不可变快照生成匿名刷新指令的纯规划器。
 *
 * <p>同时输出匿名结构化Shadow日志，日志不包含成员、岗位、内部排程或奖励明细。</p>
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.07.17
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OcRefreshInstructionPlanner {
    /**
     * 搜索墙钟超时。NOV/PN真实只读回放显示单次求解最坏约3.2秒且由确定性组合
     * 预算先截断；5秒保留必要余量，仅作兜底，不作为常规截断手段。
     */
    private static final Duration SEARCH_TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_REFRESH_SEARCH_COUNT = 20;

    private final OcRefreshSafetyRequestFactory requestFactory;
    private final OcRefreshModeSelector modeSelector;
    private final OcCurrentOccupancyCalculator occupancyCalculator;
    private final OcReplanWindowCalculator replanWindowCalculator;

    /**
     * 生成指定模式的刷新指令。
     *
     * @param snapshot 同一规划周期内的不可变快照
     * @param mode     刷新策略模式
     * @return 不包含成员分配的刷新操作指令
     */
    public OcRefreshInstructionPlan plan(OcPlanningSnapshot snapshot, OcPlanMode mode) {
        return plan(snapshot, mode, false);
    }

    /**
     * 生成指定模式的刷新指令，并可标记本次规划前随机结果已确认变化。
     *
     * <p>{@code randomOutcomeRefreshed}的调用前置条件是已确认的游戏随机结果状态变化事件，
     * 不是完成本地OC数据同步；完成本地同步后调用方必须传{@code false}。
     * 仅在已确认随机结果改变时，旧建议才立即失效，
     * 重评估窗口收敛为立即重评估并输出随机结果变化原因码。</p>
     *
     * @param snapshot               同一规划周期内的不可变快照
     * @param mode                   刷新策略模式
     * @param randomOutcomeRefreshed 本次规划前是否已确认Torn随机结果发生变化
     * @return 不包含成员分配的刷新操作指令
     */
    public OcRefreshInstructionPlan plan(OcPlanningSnapshot snapshot, OcPlanMode mode,
                                         boolean randomOutcomeRefreshed) {
        OcRefreshPlanningContext context = requestFactory.create(snapshot);
        boolean configurationValid = context.configurationStatus() == OcConfigurationStatusEnum.VALID;
        Map<String, OcValueEvidence> evidence = requestFactory.buildEvidenceByTemplate(context,
                snapshot);
        OcRefreshSafetyResult safety = configurationValid
                ? new OcRefreshSafetySolver(SEARCH_TIMEOUT, MAX_REFRESH_SEARCH_COUNT)
                .solve(context.request(), evidence, context.riskFlags(), context.reasonCodes())
                : notEvaluatedResult(context);
        Optional<SafeCandidate> selected = configurationValid
                ? modeSelector.selectCandidate(safety, mode) : Optional.empty();
        OcCurrentOccupancySummary occupancySummary = occupancyCalculator.calculate(snapshot);
        return buildPlan(snapshot, mode, context, safety, selected, occupancySummary,
                randomOutcomeRefreshed);
    }

    /**
     * 构造配置无效时未参与求解的空结果。
     *
     * @param context 刷新规划上下文
     * @return 证明状态为未求解的空结果
     */
    private OcRefreshSafetyResult notEvaluatedResult(OcRefreshPlanningContext context) {
        OcTimelineSafetyAssessment assessment = new OcTimelineSafetyAssessment(
                context.configurationStatus(), OcProofStatusEnum.NOT_EVALUATED,
                context.riskFlags(), false, context.reasonCodes(), List.of(), null,
                context.request().planningTime());
        return new OcRefreshSafetyResult(assessment, List.of(), false, 0,
                OcSearchTelemetry.empty(), context.warnings());
    }

    /**
     * 组装最终匿名刷新指令。
     *
     * @param snapshot               规划快照
     * @param mode                   刷新策略模式
     * @param context                刷新规划上下文
     * @param safety                 时间线求解结果
     * @param selected               已选安全候选
     * @param occupancySummary       当前现实占用摘要
     * @param randomOutcomeRefreshed 本次规划前是否刚从Torn刷新随机结果
     * @return 匿名刷新指令
     */
    private OcRefreshInstructionPlan buildPlan(OcPlanningSnapshot snapshot, OcPlanMode mode,
                                               OcRefreshPlanningContext context,
                                               OcRefreshSafetyResult safety,
                                               Optional<SafeCandidate> selected,
                                               OcCurrentOccupancySummary occupancySummary,
                                               boolean randomOutcomeRefreshed) {
        OcTimelineSafetyAssessment assessment = safety.assessment();
        Set<OcRiskFlagEnum> riskFlags = new LinkedHashSet<>(assessment.riskFlags());
        Set<OcPlanReasonCodeEnum> reasonCodes = new LinkedHashSet<>(assessment.reasonCodes());
        OcRefreshVector vector = selected.map(SafeCandidate::vector)
                .orElse(new OcRefreshVector(0, 0));
        OcReplanWindow replanWindow = replanWindow(snapshot, context, assessment);
        if (randomOutcomeRefreshed) {
            reasonCodes.add(OcPlanReasonCodeEnum.RANDOM_OUTCOME_CHANGED);
            replanWindow = replanWindowCalculator.immediateReplan(snapshot.snapshotTime());
        }
        LocalDateTime nextCriticalReleaseAt = assessment.nextCriticalReleaseAt();
        boolean pauseAllowed = OcTimelinePolicy.allowsNewPause(mode);
        boolean pauseSelected = selected.map(candidate ->
                candidate.pauseTier() != SafeCandidate.PauseTier.ZERO_PAUSE).orElse(false);
        if (pauseSelected) {
            riskFlags.add(OcRiskFlagEnum.RECOVERABLE_PAUSE_PRESENT);
        }
        OcValueEvidence.Level evidenceLevel = selected.map(SafeCandidate::valueEvidenceLevel)
                .orElse(OcValueEvidence.Level.INSUFFICIENT);
        if (modeSelector.economicEvidenceInsufficient(safety.candidates(),
                selected.orElse(null))) {
            markEconomicEvidenceInsufficient(riskFlags, reasonCodes);
        }
        List<String> warnings = collectWarnings(snapshot, context, safety);
        Duration selectedPauseDuration = selected.map(candidate ->
                candidate.timelineValue() == null ? Duration.ZERO
                        : candidate.timelineValue().actualNewPause()).orElse(null);
        OcRefreshInstructionPlan plan = new OcRefreshInstructionPlan(snapshot.factionId(),
                snapshot.snapshotTime(), mode, context.plannedEmptyOcCounts(),
                vector.normalCount(), vector.highCount(), safety.lowerBound(),
                reason(vector, mode, context, assessment, riskFlags, reasonCodes),
                context.configurationStatus(),
                assessment.proofStatus(), riskFlags, reasonCodes, nextCriticalReleaseAt,
                pauseAllowed, pauseSelected, pauseSelected ? selectedPauseDuration : null,
                replanWindow, evidenceLevel, occupancySummary, warnings);
        logShadow(plan, safety, selected.orElse(null),
                buildShadowFacts(safety, mode));
        return plan;
    }

    /**
     * 在主规划流程中一次构造Shadow所需的匿名事实，避免日志层重新执行业务选择规则。
     *
     * @param safety 时间线求解结果
     * @param mode   本次规划的刷新策略模式
     * @return Shadow匿名事实
     */
    ShadowFacts buildShadowFacts(OcRefreshSafetyResult safety, OcPlanMode mode) {
        SafeCandidate zeroBaseline = safety.zeroPauseBaseline();
        boolean recoveryActive = zeroBaseline == null && safety.recoveryBaseline() != null;
        SafeCandidate baseline = recoveryActive ? safety.recoveryBaseline() : zeroBaseline;
        boolean baselineComparable = recoveryActive
                ? safety.recoveryBaselineComparable() : safety.baselineComparable();
        int positiveCandidateCount = 0;
        boolean positiveCandidateProven = false;
        for (SafeCandidate candidate : safety.candidates()) {
            if (candidate.vector().totalCount() <= 0) {
                continue;
            }
            positiveCandidateCount++;
            positiveCandidateProven |= modeSelector.isPositiveCandidateProven(candidate, mode,
                    safety.candidates(), zeroBaseline, safety.baselineComparable(),
                    safety.recoveryBaseline(), safety.recoveryBaselineComparable());
        }
        return new ShadowFacts(baseline, baselineComparable,
                positiveCandidateCount, positiveCandidateProven,
                positiveCandidateCount > 0 && !positiveCandidateProven);
    }

    /**
     * 标记收益证据不足：仅作为匿名事实提示，不得据此提高刷新或停转建议。
     *
     * @param riskFlags   风险标记输出集合
     * @param reasonCodes 原因码输出集合
     */
    private void markEconomicEvidenceInsufficient(Set<OcRiskFlagEnum> riskFlags,
                                                  Set<OcPlanReasonCodeEnum> reasonCodes) {
        riskFlags.add(OcRiskFlagEnum.ECONOMIC_EVIDENCE_INSUFFICIENT);
        reasonCodes.add(OcPlanReasonCodeEnum.ECONOMIC_EVIDENCE_INSUFFICIENT);
    }

    /**
     * 计算当前建议的重新评估窗口。
     *
     * @param snapshot   规划快照
     * @param context    刷新规划上下文
     * @param assessment 时间线安全评估
     * @return 重新评估窗口
     */
    private OcReplanWindow replanWindow(OcPlanningSnapshot snapshot,
                                        OcRefreshPlanningContext context,
                                        OcTimelineSafetyAssessment assessment) {
        List<LocalDateTime> events = new ArrayList<>();
        List<LocalDateTime> boundaries = new ArrayList<>();
        if (assessment.nextCriticalReleaseAt() != null) {
            events.add(assessment.nextCriticalReleaseAt());
        }
        context.request().obligations().forEach(obligation -> {
            if (obligation.firstJoinDeadline() != null) {
                boundaries.add(obligation.firstJoinDeadline());
            }
            LocalDateTime readyAt = obligation.demand().readyAt();
            if (readyAt != null && readyAt.isAfter(snapshot.snapshotTime())) {
                boundaries.add(readyAt);
                events.add(readyAt);
            }
        });
        if (assessment.proofWindowEnd() != null) {
            boundaries.add(assessment.proofWindowEnd().plus(OcTimelinePolicy.REPLAN_LEAD));
        }
        return replanWindowCalculator.calculate(snapshot.snapshotTime(), events, boundaries);
    }

    /**
     * 合并快照、策略、上下文和求解警告。
     *
     * @param snapshot 规划快照
     * @param context  刷新规划上下文
     * @param safety   时间线求解结果
     * @return 合并后的警告
     */
    private List<String> collectWarnings(OcPlanningSnapshot snapshot,
                                         OcRefreshPlanningContext context,
                                         OcRefreshSafetyResult safety) {
        List<String> warnings = new ArrayList<>(snapshot.warnings());
        warnings.addAll(snapshot.policy().validationWarnings());
        warnings.addAll(context.warnings());
        warnings.addAll(safety.warnings());
        return warnings;
    }

    /**
     * 根据配置状态、证明状态、模式、风险事实和已选向量生成简短匿名原因。
     *
     * @param selected    已选刷新向量
     * @param mode        刷新策略模式
     * @param context     刷新规划上下文
     * @param assessment  时间线安全评估
     * @param riskFlags   生效风险标记集合
     * @param reasonCodes 生效原因码集合
     * @return 不含成员、ID、岗位、金额的刷新建议原因
     */
    private String reason(OcRefreshVector selected, OcPlanMode mode,
                          OcRefreshPlanningContext context,
                          OcTimelineSafetyAssessment assessment,
                          Set<OcRiskFlagEnum> riskFlags,
                          Set<OcPlanReasonCodeEnum> reasonCodes) {
        if (context.configurationStatus() != OcConfigurationStatusEnum.VALID) {
            return "帮派OC配置异常，请联系管理员检查";
        }
        if (isNearBoundary(assessment)) {
            return "马上就要有OC到期或结算（30分钟内），请稍后再查";
        }
        if (riskFlags.contains(OcRiskFlagEnum.DEADLOCK_RISK)) {
            return "当前人手极紧，新开容易卡死现有队伍";
        }
        if (riskFlags.contains(OcRiskFlagEnum.HARD_OBLIGATION_AT_RISK)) {
            return "现有队伍或高阶链人手告急，需先保老队";
        }
        if (selected.totalCount() > 0) {
            return "当前空闲与后续释放人手充足，可安全开新队";
        }
        return noRefreshReason(mode, context, assessment, riskFlags, reasonCodes);
    }

    /**
     * 判断是否已进入临近业务边界的操作提前区间。
     *
     * @param assessment 时间线安全评估
     * @return 证明窗口已失效或已进入操作提前区间时返回true
     */
    private boolean isNearBoundary(OcTimelineSafetyAssessment assessment) {
        return assessment.reasonCodes().contains(
                OcPlanReasonCodeEnum.PROOF_WINDOW_EXPIRED_FOR_NEW_REFRESH)
                || assessment.reasonCodes().contains(
                OcPlanReasonCodeEnum.REPLAN_LEAD_TIME_ALREADY_ENTERED);
    }

    /**
     * 为零刷新结果生成简短匿名原因，覆盖超时、预算受限、保守遇现状停转、收益证据不足、
     * 启发式未证明、无有效刷新池及现有队伍缺口或成员余量不足。
     *
     * @param mode        刷新策略模式
     * @param context     刷新规划上下文
     * @param assessment  时间线安全评估
     * @param riskFlags   生效风险标记集合
     * @param reasonCodes 生效原因码集合
     * @return 简短的零刷新原因
     */
    private String noRefreshReason(OcPlanMode mode, OcRefreshPlanningContext context,
                                   OcTimelineSafetyAssessment assessment,
                                   Set<OcRiskFlagEnum> riskFlags,
                                   Set<OcPlanReasonCodeEnum> reasonCodes) {
        if (assessment.proofStatus() == OcProofStatusEnum.UNPROVEN_TIMEOUT) {
            return "排期过于复杂导致计算超时，保守暂不开新队";
        }
        if (assessment.proofStatus() == OcProofStatusEnum.UNPROVEN_SEARCH_BUDGET
                || assessment.lowerBound()) {
            return "排期分支过多导致计算触顶，保守暂不开新队";
        }
        if (isConservativePauseBlocked(mode, riskFlags)) {
            return "当前已有队伍需要等停转，保守模式不建议新开";
        }
        if (isEconomicEvidenceInsufficient(riskFlags, reasonCodes)) {
            return "历史收益数据不足，收益模式暂不建议新开";
        }
        if (assessment.proofStatus() == OcProofStatusEnum.UNPROVEN_HEURISTIC_MISS) {
            return "现有空闲人手不够同时保老队又开新队";
        }
        if (context.request().normalTemplates().isEmpty()
                && context.request().highChains().isEmpty()) {
            return "帮派未配置可自动规划的OC列表";
        }
        if (hasExistingTeamGap(context)) {
            return "现有队伍还有较多空位，空闲人手需优先补老队";
        }
        return "空闲达标人手不足，暂不够安全开新队";
    }

    /**
     * 判断是否为保守模式遇到现状可恢复停转而阻断新增刷新。
     *
     * @param mode      刷新策略模式
     * @param riskFlags 生效风险标记集合
     * @return 保守模式且存在可恢复停转时返回true
     */
    private boolean isConservativePauseBlocked(OcPlanMode mode,
                                               Set<OcRiskFlagEnum> riskFlags) {
        return mode == OcPlanMode.CONSERVATIVE
                && riskFlags.contains(OcRiskFlagEnum.RECOVERABLE_PAUSE_PRESENT);
    }

    /**
     * 判断是否已标记收益证据不足。
     *
     * @param riskFlags   生效风险标记集合
     * @param reasonCodes 生效原因码集合
     * @return 存在收益证据不足事实时返回true
     */
    private boolean isEconomicEvidenceInsufficient(Set<OcRiskFlagEnum> riskFlags,
                                                   Set<OcPlanReasonCodeEnum> reasonCodes) {
        return riskFlags.contains(OcRiskFlagEnum.ECONOMIC_EVIDENCE_INSUFFICIENT)
                || reasonCodes.contains(OcPlanReasonCodeEnum.ECONOMIC_EVIDENCE_INSUFFICIENT);
    }

    /**
     * 判断当前是否存在占用成员余量的既有队伍缺口或计划内待启动义务。
     *
     * @param context 刷新规划上下文
     * @return 存在待补位空缺或计划内无人OC时返回true
     */
    private boolean hasExistingTeamGap(OcRefreshPlanningContext context) {
        if (!context.plannedEmptyOcCounts().isEmpty()) {
            return true;
        }
        return context.request().obligations().stream()
                .anyMatch(obligation -> !obligation.demand().getVacantSlots().isEmpty());
    }

    /**
     * 输出匿名结构化Shadow日志，不记录成员、岗位、内部排程或奖励明细。
     * 搜索遥测按一次规划汇总，不逐分支输出。
     *
     * @param plan     已生成的刷新指令
     * @param safety   时间线求解结果，提供耗时与搜索遥测
     * @param selected 已选候选的匿名价值事实
     * @param facts    主流程预先计算的匿名Shadow事实
     */
    private void logShadow(OcRefreshInstructionPlan plan, OcRefreshSafetyResult safety,
                           SafeCandidate selected, ShadowFacts facts) {
        OcSearchTelemetry telemetry = safety.searchTelemetry();
        SafeCandidate baseline = facts.baseline();
        log.info("OC新队Shadow: factionId={}, mode={}, snapshotTime={}, configurationStatus={}, "
                        + "proofStatus={}, riskFlags={}, lowerBound={}, selectedVector=({},{}), "
                        + "nextCriticalReleaseAt={}, nextReplanAt={}, latestReplanAt={}, "
                        + "pauseAllowed={}, pauseSelected={}, pendingEmptyCount={}, "
                        + "reasonCodes={}, warningCount={}, solveElapsedMillis={}, "
                        + "combinationEvaluations={}, budgetTruncations={}, "
                        + "alternativesCapHits={}, selectedActualIncrementalMemberDays={}, "
                        + "selectedAnchorCount={}, selectedValueEvidenceLevel={}, "
                        + "selectedGuaranteedReleaseAt={}, selectedAvoidableExpiryPressure={}, "
                        + "selectedPauseCandidateStrictlyBetterThanBaseline={}, "
                        + "selectedBalancedPauseCandidateEligible={}, "
                        + "baselineActualIncrementalMemberDays={}, baselineAnchorCount={}, "
                        + "baselineValueEvidenceLevel={}, baselineGuaranteedReleaseAt={}, "
                        + "baselineAvoidableExpiryPressure={}, zeroPauseBaselineComparable={}, "
                        + "baselineVectorTotalCount={}, positiveCandidateCount={}, "
                        + "positiveCandidateProven={}, failClosedOnly={}",
                plan.factionId(), plan.mode(), plan.snapshotTime(),
                plan.configurationStatus(), plan.proofStatus(), plan.riskFlags(),
                plan.lowerBound(), plan.normalRefreshCount(), plan.highRefreshCount(),
                plan.nextCriticalReleaseAt(), plan.replanWindow().nextReplanAt(),
                plan.replanWindow().latestReplanAt(), plan.pauseAllowed(),
                plan.pauseSelected(), plan.plannedEmptyOcCounts().values().stream()
                        .mapToInt(Integer::intValue).sum(),
                plan.reasonCodes(), plan.warnings().size(), safety.elapsedMillis(),
                telemetry.combinationEvaluations(), telemetry.budgetTruncations(),
                telemetry.alternativesCapHits(), selectedMemberDays(selected),
                selected == null ? null : selected.anchorCount(),
                selected == null ? null : selected.valueEvidenceLevel(),
                selected == null ? null : selected.guaranteedEarliestReleaseAt(),
                selected == null || selected.timelineValue() == null
                        ? null : selected.timelineValue().avoidableExpiryPressure(),
                selected == null ? null : selected.pauseCandidateStrictlyBetterThanBaseline(),
                selected == null ? null : selected.balancedPauseCandidateEligible(),
                selectedMemberDays(baseline), baseline == null ? null : baseline.anchorCount(),
                baseline == null ? null : baseline.valueEvidenceLevel(),
                baseline == null ? null : baseline.guaranteedEarliestReleaseAt(),
                baseline == null || baseline.timelineValue() == null
                        ? null : baseline.timelineValue().avoidableExpiryPressure(),
                facts.baselineComparable(),
                baseline == null ? null : baseline.vector().totalCount(),
                facts.positiveCandidateCount(), facts.positiveCandidateProven(),
                facts.failClosedOnly());
    }

    private Integer selectedMemberDays(SafeCandidate candidate) {
        return candidate == null || candidate.timelineValue() == null
                ? null : candidate.timelineValue().actualIncrementalMemberDays();
    }

    /**
     * Shadow日志使用的匿名主流程事实，不包含成员或岗位明细。
     *
     * @param baseline                已选择的零停转基准
     * @param baselineComparable      基准是否可比较
     * @param positiveCandidateCount  正向候选数量
     * @param positiveCandidateProven 是否证明正向候选
     * @param failClosedOnly          是否仅证明fail-closed路径
     */
    record ShadowFacts(
            SafeCandidate baseline,
            boolean baselineComparable,
            int positiveCandidateCount,
            boolean positiveCandidateProven,
            boolean failClosedOnly) {
    }
}
