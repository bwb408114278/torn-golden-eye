package pn.torn.goldeneye.torn.service.faction.oc.planning.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.repository.model.faction.oc.OcPlanningRewardStatsDO;
import pn.torn.goldeneye.repository.model.faction.oc.TornFactionOcDO;
import pn.torn.goldeneye.repository.model.setting.TornSettingOcChainDO;
import pn.torn.goldeneye.repository.model.setting.TornSettingOcPlanProfileDO;
import pn.torn.goldeneye.torn.model.faction.crime.planning.*;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshSafetyResult.SafeCandidate;
import pn.torn.goldeneye.torn.service.faction.oc.planning.chain.OcChainPlanningService;
import pn.torn.goldeneye.torn.service.faction.oc.planning.chain.OcExistingTimelineReconstructor;
import pn.torn.goldeneye.torn.service.faction.oc.planning.evidence.OcRewardEvidenceCalculator;
import pn.torn.goldeneye.torn.service.faction.oc.planning.policy.OcRefreshModeSelector;
import pn.torn.goldeneye.torn.service.faction.oc.planning.snapshot.OcCurrentOccupancyCalculator;
import pn.torn.goldeneye.torn.service.faction.oc.planning.snapshot.OcRefreshSafetyRequestFactory;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcReplanWindowCalculator;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OC刷新指令规划器测试。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
@DisplayName("OC刷新指令规划")
class OcRefreshInstructionPlannerTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 7, 16, 15, 0);

    @Test
    @DisplayName("三模式使用同一事实时间线且不按比例缩放")
    void shouldUseSameTimelineForAllModesWithoutPercentageScaling() {
        OcPlanningSnapshot snapshot = snapshot();
        OcRefreshInstructionPlanner planner = planner();

        OcRefreshInstructionPlan conservative = planner.plan(snapshot, OcPlanMode.CONSERVATIVE);
        OcRefreshInstructionPlan balanced = planner.plan(snapshot, OcPlanMode.BALANCED);
        OcRefreshInstructionPlan profit = planner.plan(snapshot, OcPlanMode.PROFIT);

        assertEquals(1, conservative.normalRefreshCount());
        assertEquals(1, balanced.normalRefreshCount());
        assertEquals(1, profit.normalRefreshCount());
        assertEquals(0, profit.highRefreshCount());
        assertEquals(OcConfigurationStatusEnum.VALID, profit.configurationStatus());
        assertEquals(OcProofStatusEnum.PROVEN_SAFE, profit.proofStatus());
        assertFalse(profit.replanWindow().nextReplanAt().isBefore(NOW));
        assertFalse(profit.replanWindow().latestReplanAt().isBefore(NOW));
        assertEquals(Map.of(), profit.plannedEmptyOcCounts());
        assertEquals(0, profit.occupancySummary().currentTeamCount());
        assertEquals(6, profit.occupancySummary().qualifiedMemberCount());
        assertEquals(6, profit.occupancySummary().idleQualifiedMemberCount());
    }

    @Test
    @DisplayName("计划内高阶根链冲突时应停止刷新建议")
    void shouldFailClosedWhenPlannedHighRootHasConflictingChains() {
        OcPlanningSnapshot snapshot = snapshot();
        String rootKey = OcPlanningSnapshot.ocKey(8, "Normal");
        Map<String, TornSettingOcPlanProfileDO> profiles = new HashMap<>(snapshot.profiles());
        profiles.put(rootKey, profile("Normal", 8, "HIGH_CHAIN_ROOT"));
        profiles.put(OcPlanningSnapshot.ocKey(9, "Child"), profile("Child", 9, "CHAIN_ONLY"));
        profiles.put(OcPlanningSnapshot.ocKey(9, "Other"), profile("Other", 9, "CHAIN_ONLY"));
        Map<String, List<OcPlanSlot>> slots = new HashMap<>(snapshot.slotTemplates());
        profiles.keySet().forEach(key -> slots.putIfAbsent(key,
                List.of(new OcPlanSlot("Worker#1", "Worker", 60, 1, null))));
        OcPlanningSnapshot conflicted = new OcPlanningSnapshot(snapshot.factionId(), NOW,
                snapshot.policy(), snapshot.activeOcs(), snapshot.slotsByOcId(),
                snapshot.members(), profiles,
                List.of(edge("A", "Child"), edge("B", "Other")), slots,
                Set.of(), Map.of(), List.of());
        OcRefreshInstructionPlanner planner = planner();

        OcRefreshInstructionPlan result = planner.plan(conflicted, OcPlanMode.PROFIT);

        assertEquals(0, result.normalRefreshCount());
        assertEquals(0, result.highRefreshCount());
        assertEquals(OcConfigurationStatusEnum.INVALID, result.configurationStatus());
        assertFalse(result.warnings().isEmpty());
    }

    @Test
    @DisplayName("策略存在校验警告时应停止刷新建议")
    void shouldFailClosedWhenPolicyContainsValidationWarning() {
        OcPlanningSnapshot snapshot = snapshot();
        OcFactionPlanningPolicy invalidPolicy = new OcFactionPlanningPolicy(1L,
                OcEvaluationMode.POSITION_WEIGHT,
                snapshot.policy().enabledOcKeys(), List.of("容量比例配置非法"));
        OcPlanningSnapshot invalid = new OcPlanningSnapshot(snapshot.factionId(), NOW,
                invalidPolicy, snapshot.activeOcs(), snapshot.slotsByOcId(), snapshot.members(),
                snapshot.profiles(), snapshot.chains(), snapshot.slotTemplates(),
                snapshot.invalidOcKeys(), Map.of(), List.of());
        OcRefreshInstructionPlanner planner = planner();

        OcRefreshInstructionPlan result = planner.plan(invalid, OcPlanMode.PROFIT);

        assertEquals(0, result.normalRefreshCount());
        assertEquals(0, result.highRefreshCount());
        assertEquals("帮派OC配置异常，请联系管理员检查", result.reason());
        assertFalse(result.reason().contains("现在"), result.reason());
        assertTrue(result.warnings().stream().anyMatch(
                warning -> warning.contains("容量比例")));
    }

    @Test
    @DisplayName("刚刷新随机结果后规划应收敛为立即重评估并输出随机结果变化原因码")
    void shouldCollapseReplanWindowWhenRandomOutcomeRefreshed() {
        OcRefreshInstructionPlan plan = planner().plan(snapshot(), OcPlanMode.BALANCED, true);

        assertTrue(plan.reasonCodes().stream().anyMatch(code ->
                code == pn.torn.goldeneye.torn.model.faction.crime.planning.OcPlanReasonCodeEnum.RANDOM_OUTCOME_CHANGED));
        assertEquals(NOW, plan.replanWindow().nextReplanAt());
        assertEquals(NOW, plan.replanWindow().latestReplanAt());
    }

    @Test
    @DisplayName("链实例分叉的硬义务风险应贯穿最终计划和匿名Shadow")
    void shouldPropagateForkedChainRiskToFinalPlan() {
        TornFactionOcDO root = new TornFactionOcDO();
        root.setId(1L);
        root.setName("Root");
        root.setRank(8);
        root.setStatus("Recruiting");
        root.setReadyTime(NOW.plusHours(8));
        root.setCreateTime(NOW);
        TornFactionOcDO firstChild = new TornFactionOcDO();
        firstChild.setId(2L);
        firstChild.setName("Child");
        firstChild.setRank(9);
        firstChild.setStatus("Recruiting");
        firstChild.setReadyTime(NOW.plusHours(24));
        firstChild.setCreateTime(NOW);
        firstChild.setPreviousOcId(1L);
        TornFactionOcDO secondChild = new TornFactionOcDO();
        secondChild.setId(3L);
        secondChild.setName("Child");
        secondChild.setRank(9);
        secondChild.setStatus("Recruiting");
        secondChild.setReadyTime(NOW.plusHours(24));
        secondChild.setCreateTime(NOW);
        secondChild.setPreviousOcId(1L);
        String rootKey = OcPlanningSnapshot.ocKey(8, "Root");
        String childKey = OcPlanningSnapshot.ocKey(9, "Child");
        Map<String, TornSettingOcPlanProfileDO> profiles = new HashMap<>();
        profiles.put(rootKey, profile("Root", 8, "NORMAL_7_8"));
        profiles.put(childKey, profile("Child", 9, "CHAIN_ONLY"));
        Map<String, List<OcPlanSlot>> slots = new HashMap<>();
        slots.put(rootKey, List.of(new OcPlanSlot("Worker#1", "Worker", 60, 1, null)));
        slots.put(childKey, List.of(new OcPlanSlot("Worker#1", "Worker", 60, 1, null)));
        TornSettingOcChainDO edge = new TornSettingOcChainDO();
        edge.setChainCode("A");
        edge.setParentOcName("Root");
        edge.setParentRank(8);
        edge.setChildOcName("Child");
        edge.setChildRank(9);
        edge.setSequenceNo(1);
        OcFactionPlanningPolicy policy = new OcFactionPlanningPolicy(1L,
                OcEvaluationMode.POSITION_WEIGHT, Set.of(rootKey, childKey), List.of());
        OcPlanningSnapshot snapshot = new OcPlanningSnapshot(1L, NOW, policy,
                List.of(root, firstChild, secondChild), Map.of(), List.of(),
                profiles, List.of(edge), slots, Set.of(), Map.of(), List.of());

        OcRefreshInstructionPlan plan = planner().plan(snapshot, OcPlanMode.PROFIT);

        assertTrue(plan.riskFlags().contains(OcRiskFlagEnum.HARD_OBLIGATION_AT_RISK),
                plan.riskFlags().toString());
        assertTrue(plan.reasonCodes().contains(OcPlanReasonCodeEnum.CHAIN_MAPPING_AMBIGUOUS),
                plan.reasonCodes().toString());
        assertEquals(0, plan.normalRefreshCount());
        assertEquals(0, plan.highRefreshCount());
        assertEquals(OcConfigurationStatusEnum.INVALID, plan.configurationStatus());
    }

    @Test
    @DisplayName("证据不足的正向候选不得被Shadow标记为已证明")
    void shouldMarkShadowFailClosedWhenPositiveCandidateEvidenceIsInsufficient() {
        SafeCandidate candidate = new SafeCandidate(new OcRefreshVector(1, 0),
                SafeCandidate.PauseTier.ZERO_PAUSE,
                new OcTimelineValueSummary(null, 10, java.time.Duration.ZERO,
                        java.time.Duration.ZERO, false, NOW.plusHours(2), 8, 2, 1,
                        OcValueEvidence.Level.INSUFFICIENT),
                1, OcValueEvidence.Level.INSUFFICIENT, false, false, false);
        OcTimelineSafetyAssessment assessment = new OcTimelineSafetyAssessment(
                OcConfigurationStatusEnum.VALID, OcProofStatusEnum.PROVEN_SAFE, Set.of(),
                false, Set.of(), List.of(), null, null);
        OcRefreshSafetyResult safety = new OcRefreshSafetyResult(assessment,
                List.of(candidate), false, 1L, OcSearchTelemetry.empty(), List.of(),
                null, false);

        OcRefreshInstructionPlanner.ShadowFacts facts = planner().buildShadowFacts(safety,
                OcPlanMode.BALANCED);

        assertEquals(1, facts.positiveCandidateCount());
        assertFalse(facts.positiveCandidateProven());
        assertTrue(facts.failClosedOnly());
    }

    @Test
    @DisplayName("均衡模式下未准入的均衡级停转候选不得被Shadow标记为已证明")
    void shouldMarkShadowFailClosedWhenBalancedPauseCandidateNotEligible() {
        SafeCandidate candidate = new SafeCandidate(new OcRefreshVector(2, 0),
                SafeCandidate.PauseTier.WITHIN_BALANCED,
                new OcTimelineValueSummary(null, 10, java.time.Duration.ZERO,
                        java.time.Duration.ZERO, false, NOW.plusHours(2), 8, 2, 1,
                        OcValueEvidence.Level.INSUFFICIENT),
                1, OcValueEvidence.Level.INSUFFICIENT, false, false, false);
        OcTimelineSafetyAssessment assessment = new OcTimelineSafetyAssessment(
                OcConfigurationStatusEnum.VALID, OcProofStatusEnum.PROVEN_SAFE, Set.of(),
                false, Set.of(), List.of(), null, null);
        OcRefreshSafetyResult safety = new OcRefreshSafetyResult(assessment,
                List.of(candidate), false, 1L, OcSearchTelemetry.empty(), List.of(),
                null, false);

        OcRefreshInstructionPlanner.ShadowFacts facts = planner().buildShadowFacts(safety,
                OcPlanMode.BALANCED);

        assertEquals(1, facts.positiveCandidateCount());
        assertFalse(facts.positiveCandidateProven(),
                "均衡级停转候选未通过均衡准入时Shadow必须保持fail-closed");
        assertTrue(facts.failClosedOnly());
    }

    @Test
    @DisplayName("具备完整收益资格的收益级停转候选在均衡模式Shadow必须保持fail-closed")
    void shouldNotProveProfitPauseCandidateInBalancedShadow() {
        SafeCandidate zeroRefreshBaseline = new SafeCandidate(new OcRefreshVector(0, 0),
                SafeCandidate.PauseTier.ZERO_PAUSE,
                new OcTimelineValueSummary(BigDecimal.valueOf(100), 10,
                        java.time.Duration.ZERO, java.time.Duration.ZERO, false,
                        NOW.plusHours(2), 8, 2, 1, OcValueEvidence.Level.REWARD_FLOOR),
                1, OcValueEvidence.Level.REWARD_FLOOR, true, false, false);
        SafeCandidate profitPauseCandidate = new SafeCandidate(new OcRefreshVector(2, 0),
                SafeCandidate.PauseTier.WITHIN_PROFIT,
                new OcTimelineValueSummary(BigDecimal.valueOf(200), 10,
                        java.time.Duration.ZERO, java.time.Duration.ZERO, false,
                        NOW.plusHours(2), 8, 2, 1, OcValueEvidence.Level.REWARD_FLOOR),
                1, OcValueEvidence.Level.REWARD_FLOOR, true, true, false);
        OcTimelineSafetyAssessment assessment = new OcTimelineSafetyAssessment(
                OcConfigurationStatusEnum.VALID, OcProofStatusEnum.PROVEN_SAFE, Set.of(),
                false, Set.of(), List.of(), null, null);
        OcRefreshSafetyResult safety = new OcRefreshSafetyResult(assessment,
                List.of(profitPauseCandidate), false, 1L, OcSearchTelemetry.empty(),
                List.of(), zeroRefreshBaseline, true);
        OcRefreshInstructionPlanner planner = planner();

        OcRefreshInstructionPlanner.ShadowFacts balancedFacts = planner.buildShadowFacts(
                safety, OcPlanMode.BALANCED);
        OcRefreshInstructionPlanner.ShadowFacts profitFacts = planner.buildShadowFacts(
                safety, OcPlanMode.PROFIT);

        assertEquals(1, balancedFacts.positiveCandidateCount());
        assertFalse(balancedFacts.positiveCandidateProven(),
                "收益级停转候选不可被均衡模式Shadow计为已证明");
        assertTrue(balancedFacts.failClosedOnly());
        assertTrue(profitFacts.positiveCandidateProven(),
                "收益模式下同一候选仍应按既有收益逻辑计为已证明");
        assertFalse(profitFacts.failClosedOnly());
    }

    private TornSettingOcPlanProfileDO profile(String name, int rank, String pool) {
        TornSettingOcPlanProfileDO profile = new TornSettingOcPlanProfileDO();
        profile.setOcName(name);
        profile.setRank(rank);
        profile.setSpawnPool(pool);
        profile.setPlanStatus("READY");
        return profile;
    }

    private TornSettingOcChainDO edge(String code, String child) {
        TornSettingOcChainDO edge = new TornSettingOcChainDO();
        edge.setChainCode(code);
        edge.setParentOcName("Normal");
        edge.setParentRank(8);
        edge.setChildOcName(child);
        edge.setChildRank(9);
        edge.setSequenceNo(1);
        return edge;
    }

    private OcRefreshInstructionPlanner planner() {
        return new OcRefreshInstructionPlanner(
                new OcRefreshSafetyRequestFactory(new OcChainPlanningService(),
                        new OcExistingTimelineReconstructor(), new OcRewardEvidenceCalculator()),
                new OcRefreshModeSelector(), new OcCurrentOccupancyCalculator(),
                new OcReplanWindowCalculator());
    }

    private OcPlanningSnapshot snapshot() {
        String key = OcPlanningSnapshot.ocKey(8, "Normal");
        TornSettingOcPlanProfileDO profile = profile("Normal", 8, "NORMAL_7_8");
        OcFactionPlanningPolicy policy = new OcFactionPlanningPolicy(1L,
                OcEvaluationMode.POSITION_WEIGHT, Set.of(key), List.of());
        List<OcMemberCandidate> members = java.util.stream.LongStream.rangeClosed(10L, 15L)
                .mapToObj(id -> new OcMemberCandidate(id, "member" + id, NOW, false,
                        Map.of(OcMemberCandidate.capabilityKey(
                                8, "Normal", "Worker"), 90), Map.of()))
                .toList();
        Map<String, OcPlanningRewardStatsDO> rewardStats = Map.of(key,
                new OcPlanningRewardStatsDO(8, "Normal", 10, 10, 10, 100_000L,
                        BigDecimal.valueOf(10_000L), 9_000L));
        return new OcPlanningSnapshot(1L, NOW, policy, List.of(), Map.of(),
                members, Map.of(key, profile), List.of(),
                Map.of(key, java.util.stream.IntStream.rangeClosed(1, 6)
                        .mapToObj(index -> new OcPlanSlot("Worker#" + index,
                                "Worker", 60, index, null)).toList()),
                Set.of(), rewardStats, List.of());
    }
}
