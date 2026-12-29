package pn.torn.goldeneye.torn.service.faction.oc.planning.search;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pn.torn.goldeneye.torn.model.faction.crime.planning.*;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcRefreshSafetyResult.SafeCandidate;
import pn.torn.goldeneye.torn.service.faction.oc.planning.policy.OcRefreshModeSelector;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcProofWindow;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineEventScheduler;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineEventScheduler.CandidateRoot;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineEventScheduler.SimulationResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

/**
 * 刷新向量组合评估器测试。通过搜索器间接验证联合随机组合的顺序无关聚合、
 * 保证释放最坏值和收益级停转相对零新增停转替代时间线基准的严格比较。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
@DisplayName("刷新向量组合评估")
@ExtendWith(MockitoExtension.class)
class OcRefreshVectorEvaluatorTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 8, 1, 8, 0);

    @Mock
    private OcTimelineEventScheduler scheduler;

    @Test
    @DisplayName("停转层级应按全部组合严格单调max且不受后续零停转组合降低")
    void shouldKeepStrictMaxPauseTierAcrossCombinations() {
        stubTwoBetaProfitOnly();

        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = search();

        SafeCandidate vectorTwoZero = candidate(outcome, 2, 0);
        assertNotNull(outcome.zeroPauseBaseline());
        assertEquals(new OcRefreshVector(1, 0), outcome.zeroPauseBaseline().vector());
        assertEquals(SafeCandidate.PauseTier.WITHIN_PROFIT, vectorTwoZero.pauseTier(),
                "后续零停转组合不得降低已看到的收益级层级");
        assertTrue(vectorTwoZero.zeroPauseBaselineComparable(),
                "已证明零停转正向量(1,0)必须构成可比较基准");
        OcRefreshModeSelector selector = new OcRefreshModeSelector();
        assertEquals(new OcRefreshVector(1, 0),
                selector.select(selectorResult(outcome), OcPlanMode.PROFIT));
    }

    @Test
    @DisplayName("存在可行零停转替代时间线基准且价值严格更优时收益级正向量可达")
    void shouldPromoteProfitVectorOnlyWhenStrictlyBetterThanProvenZeroPauseBaseline() {
        stubTwoBetaProfitOnly();

        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = search();

        SafeCandidate vectorTwoZero = candidate(outcome, 2, 0);
        assertTrue(vectorTwoZero.zeroPauseBaselineComparable(),
                "评估(2,0)时(1,0)零停转正向量基准必须参与比较");
        assertFalse(vectorTwoZero.pauseCandidateStrictlyBetterThanBaseline(),
                "候选保证释放延后时，即使金额更高也必须拒绝");
        OcRefreshModeSelector selector = new OcRefreshModeSelector();
        assertEquals(new OcRefreshVector(1, 0),
                selector.select(selectorResult(outcome), OcPlanMode.PROFIT),
                "保证释放延后的WITHIN_PROFIT正向量不得被收益模式实际选中");
    }

    @Test
    @DisplayName("候选令既有义务延后10小时而零停转基准不延后时应被拒绝")
    void shouldRejectProfitCandidateThatDelaysExistingObligations() {
        when(scheduler.simulate(any(), anyList(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    List<CandidateRoot> roots = invocation.getArgument(1);
                    Duration allowedPause = invocation.getArgument(2);
                    if (roots.size() >= 3) {
                        return infeasibleResult();
                    }
                    if (roots.isEmpty()) {
                        return feasibleResult(NOW.plusHours(2));
                    }
                    if (allowedPause.isZero()
                            || allowedPause.equals(Duration.ofHours(6))) {
                        return infeasibleResult();
                    }
                    return profitResult(Duration.ofHours(10), 3, NOW.plusHours(4));
                });

        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = search(
                request("Alpha"), evidence("Alpha", BigDecimal.ZERO,
                        OcValueEvidence.Level.OBSERVED_REWARD));

        SafeCandidate vectorOneZero = candidate(outcome, 1, 0);
        assertEquals(SafeCandidate.PauseTier.WITHIN_PROFIT, vectorOneZero.pauseTier());
        assertTrue(vectorOneZero.zeroPauseBaselineComparable());
        assertFalse(vectorOneZero.pauseCandidateStrictlyBetterThanBaseline(),
                "价值相同但既有义务延迟10小时的候选不得视为严格更优");
        OcRefreshModeSelector selector = new OcRefreshModeSelector();
        assertEquals(new OcRefreshVector(0, 0),
                selector.select(selectorResult(outcome), OcPlanMode.PROFIT));
    }

    @Test
    @DisplayName("金额与单位人天价值未严格提高时收益级正向量必须拒绝")
    void shouldRejectProfitCandidateWhenUnitValueIsNotStrictlyBetter() {
        when(scheduler.simulate(any(), anyList(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    List<CandidateRoot> roots = invocation.getArgument(1);
                    Duration allowedPause = invocation.getArgument(2);
                    if (roots.size() >= 3) {
                        return infeasibleResult();
                    }
                    if (roots.isEmpty()) {
                        return feasibleResult(NOW.plusHours(2));
                    }
                    if (allowedPause.isZero()
                            || allowedPause.equals(Duration.ofHours(6))) {
                        return infeasibleResult();
                    }
                    return profitResult(Duration.ZERO, 10, NOW.plusHours(1));
                });

        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = search(
                request("Alpha"), evidence("Alpha", BigDecimal.ZERO,
                        OcValueEvidence.Level.OBSERVED_REWARD));

        SafeCandidate vectorOneZero = candidate(outcome, 1, 0);
        assertTrue(vectorOneZero.zeroPauseBaselineComparable());
        assertFalse(vectorOneZero.pauseCandidateStrictlyBetterThanBaseline());
        OcRefreshModeSelector selector = new OcRefreshModeSelector();
        assertEquals(new OcRefreshVector(0, 0),
                selector.select(selectorResult(outcome), OcPlanMode.PROFIT),
                "金额证据存在但单位价值未严格提高时必须fail-closed");
    }

    @Test
    @DisplayName("后发现更优零停转正向量时收益级候选必须按最终基准回退")
    void shouldReevaluateProfitCandidateAgainstLaterBetterZeroPauseBaseline() {
        when(scheduler.simulate(any(), anyList(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    List<CandidateRoot> roots = invocation.getArgument(1);
                    Duration allowedPause = invocation.getArgument(2);
                    if (roots.isEmpty()) {
                        return feasibleResult(NOW.plusHours(1));
                    }
                    if (roots.size() == 2 && allowedPause.isZero()) {
                        return feasibleResult(NOW.plusHours(3));
                    }
                    if (roots.size() > 1) {
                        return infeasibleResult();
                    }
                    String name = roots.getFirst().obligation().demand().ocName();
                    if (name.equals("Alpha") && !allowedPause.isZero()
                            && !allowedPause.equals(Duration.ofHours(6))) {
                        return feasibleResult(NOW.plusHours(2));
                    }
                    if (name.equals("Beta") && allowedPause.isZero()) {
                        return feasibleResult(NOW.plusHours(3));
                    }
                    return infeasibleResult();
                });

        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = search();

        SafeCandidate profitCandidate = candidate(outcome, 1, 0);
        assertEquals(SafeCandidate.PauseTier.WITHIN_PROFIT, profitCandidate.pauseTier());
        assertTrue(outcome.candidates().stream().anyMatch(item ->
                item.vector().equals(new OcRefreshVector(2, 0))
                        && item.pauseTier() == SafeCandidate.PauseTier.ZERO_PAUSE));
        assertFalse(profitCandidate.pauseCandidateStrictlyBetterThanBaseline(),
                "最终基准必须使用后发现的更优正向零停转候选");
    }

    @Test
    @DisplayName("替代匹配上限命中不再使基准比较整体降级，但候选仍须通过收益准入")
    void shouldFailClosedProfitCandidateWhenAlternativesAreCapped() {
        when(scheduler.simulate(any(), anyList(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    List<CandidateRoot> roots = invocation.getArgument(1);
                    Duration allowedPause = invocation.getArgument(2);
                    if (roots.isEmpty()) {
                        return feasibleResult(NOW.plusHours(1));
                    }
                    if (roots.size() >= 2) {
                        return infeasibleResult();
                    }
                    if (allowedPause.isZero()
                            || allowedPause.equals(Duration.ofHours(6))) {
                        return infeasibleResult();
                    }
                    return feasibleResultWithAlternativesCap(NOW.plusHours(2));
                });

        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = search(request("Alpha"),
                evidence("Alpha", BigDecimal.valueOf(100),
                        OcValueEvidence.Level.OBSERVED_REWARD));
        SafeCandidate candidate = candidate(outcome, 1, 0);

        assertEquals(SafeCandidate.PauseTier.WITHIN_PROFIT, candidate.pauseTier());
        assertTrue(outcome.alternativesCapHits() > 0, "场景必须实际命中替代候选上限");
        assertTrue(candidate.zeroPauseBaselineComparable(),
                "命中替代候选上限本身不再把完整基准比较一刀切降级");
        assertFalse(candidate.pauseCandidateStrictlyBetterThanBaseline(),
                "候选仍须满足不新增可避免过期和单位价值等收益准入门禁");
        assertFalse(outcome.candidates().stream().anyMatch(item ->
                item.vector().equals(new OcRefreshVector(1, 0))
                        && item.pauseTier() == SafeCandidate.PauseTier.ZERO_PAUSE));
    }

    @Test
    @DisplayName("PRIOR_ONLY收益级候选与零向量金额基准不可稳定比较时应拒绝")
    void shouldRejectProfitCandidateWhenPriorNotComparableWithBaseline() {
        when(scheduler.simulate(any(), anyList(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    List<CandidateRoot> roots = invocation.getArgument(1);
                    Duration allowedPause = invocation.getArgument(2);
                    if (roots.size() >= 3) {
                        return infeasibleResult();
                    }
                    if (roots.isEmpty()) {
                        return feasibleResult(NOW.plusHours(2));
                    }
                    if (allowedPause.isZero()
                            || allowedPause.equals(Duration.ofHours(6))) {
                        return infeasibleResult();
                    }
                    return profitResult(Duration.ZERO, 0, NOW.plusHours(1));
                });

        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = search(
                request("Beta"), evidence("Beta", null,
                        OcValueEvidence.Level.PRIOR_ONLY));

        SafeCandidate vectorOneZero = candidate(outcome, 1, 0);
        assertEquals(SafeCandidate.PauseTier.WITHIN_PROFIT, vectorOneZero.pauseTier());
        assertTrue(vectorOneZero.zeroPauseBaselineComparable());
        assertFalse(vectorOneZero.pauseCandidateStrictlyBetterThanBaseline(),
                "PRIOR_ONLY候选无法与零向量金额基准稳定比较时必须fail-closed");
        OcRefreshModeSelector selector = new OcRefreshModeSelector();
        assertEquals(new OcRefreshVector(0, 0),
                selector.select(selectorResult(outcome), OcPlanMode.PROFIT));
    }

    @Test
    @DisplayName("保证释放时间应取全部组合最早完整释放中的最晚值")
    void shouldUseWorstCombinationReleaseAsGuaranteedRelease() {
        when(scheduler.simulate(any(), anyList(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    List<CandidateRoot> roots = invocation.getArgument(1);
                    if (twoBeta(roots)) {
                        return feasibleResult(NOW.plusHours(20));
                    }
                    if (mixed(roots)) {
                        return feasibleResult(NOW.plusHours(12));
                    }
                    if (twoAlpha(roots)) {
                        return feasibleResult(NOW.plusHours(8));
                    }
                    return feasibleResult(NOW.plusHours(1));
                });

        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = search();

        SafeCandidate vectorTwoZero = candidate(outcome, 2, 0);
        assertEquals(NOW.plusHours(20), vectorTwoZero.guaranteedEarliestReleaseAt(),
                "保证释放必须取组合最早释放中的最晚值");
    }

    @Test
    @DisplayName("缺失释放事件的组合应显式降级为保证释放不可用")
    void shouldDowngradeGuaranteedReleaseWhenAnyCombinationHasNoRelease() {
        when(scheduler.simulate(any(), anyList(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    List<CandidateRoot> roots = invocation.getArgument(1);
                    if (mixed(roots)) {
                        return feasibleResult(null);
                    }
                    if (twoAlpha(roots)) {
                        return feasibleResult(NOW.plusHours(8));
                    }
                    return feasibleResult(NOW.plusHours(1));
                });

        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = search();

        SafeCandidate vectorTwoZero = candidate(outcome, 2, 0);
        assertNull(vectorTwoZero.guaranteedEarliestReleaseAt(),
                "任一组合无释放事件时保证释放必须为null");
    }

    @Test
    @DisplayName("混合随机组合存在过期压力时聚合结果必须保留该风险")
    void shouldKeepExpiryPressureWhenAnyCombinationHasIt() {
        when(scheduler.simulate(any(), anyList(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    List<CandidateRoot> roots = invocation.getArgument(1);
                    if (mixed(roots)) {
                        return feasibleResult(NOW.plusHours(2), true);
                    }
                    return feasibleResult(NOW.plusHours(1), false);
                });

        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = search();

        assertTrue(candidate(outcome, 2, 0).timelineValue().avoidableExpiryPressure());
    }

    private void stubTwoBetaProfitOnly() {
        when(scheduler.simulate(any(), anyList(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    List<CandidateRoot> roots = invocation.getArgument(1);
                    Duration allowedPause = invocation.getArgument(2);
                    if (roots.size() >= 3) {
                        return infeasibleResult();
                    }
                    if (twoBeta(roots) && allowedPause.isZero()) {
                        return infeasibleResult();
                    }
                    if (twoBeta(roots) && allowedPause.equals(Duration.ofHours(6))) {
                        return infeasibleResult();
                    }
                    if (twoBeta(roots) && allowedPause.equals(Duration.ofHours(12))) {
                        return feasibleResult(NOW.plusHours(20));
                    }
                    if (mixed(roots)) {
                        return feasibleResult(NOW.plusHours(12));
                    }
                    if (twoAlpha(roots)) {
                        return feasibleResult(NOW.plusHours(8));
                    }
                    return feasibleResult(NOW.plusHours(1));
                });
    }

    private OcRefreshVectorSearcher.OcVectorSearchOutcome search() {
        return search(request(), evidence());
    }

    private OcRefreshVectorSearcher.OcVectorSearchOutcome search(
            OcRefreshSafetyRequest request, Map<String, OcValueEvidence> evidence) {
        OcRefreshVectorSearcher searcher = new OcRefreshVectorSearcher(3, scheduler);
        return searcher.search(request, evidence,
                System.nanoTime() + Duration.ofSeconds(5).toNanos(),
                OcProofWindow.valid(NOW.plusDays(1)));
    }

    private OcRefreshSafetyRequest request() {
        OcPlanSlot slot = new OcPlanSlot("Worker#1", "Worker", 60, 1, null);
        OcTeamDemand alpha = new OcTeamDemand(0L, "Alpha", 8, null,
                NOW.plusDays(7), false, List.of(slot), Set.of(), Set.of());
        OcTeamDemand beta = new OcTeamDemand(0L, "Beta", 8, null,
                NOW.plusDays(7), false, List.of(slot), Set.of(), Set.of());
        return new OcRefreshSafetyRequest(List.of(), Set.of(), List.of(), Map.of(),
                List.of(alpha, beta), List.of(), NOW);
    }

    /**
     * 构造单模板请求：仅含一个普通池模板，用于收益级停转场景的基准比较。
     *
     * @param templateName 模板名
     * @return 单模板求解请求
     */
    private OcRefreshSafetyRequest request(String templateName) {
        OcPlanSlot slot = new OcPlanSlot("Worker#1", "Worker", 60, 1, null);
        OcTeamDemand template = new OcTeamDemand(0L, templateName, 8, null,
                NOW.plusDays(7), false, List.of(slot), Set.of(), Set.of());
        return new OcRefreshSafetyRequest(List.of(), Set.of(), List.of(), Map.of(),
                List.of(template), List.of(), NOW);
    }

    private Map<String, OcValueEvidence> evidence() {
        return Map.of(
                OcPlanningSnapshot.ocKey(8, "Alpha"),
                evidenceEntry(BigDecimal.valueOf(100)),
                OcPlanningSnapshot.ocKey(8, "Beta"),
                new OcValueEvidence(OcValueEvidence.Level.OBSERVED_REWARD,
                        BigDecimal.valueOf(200), 10, NOW.plusHours(8), true, 8, 2, 1));
    }

    private OcValueEvidence evidenceEntry(BigDecimal value) {
        return new OcValueEvidence(OcValueEvidence.Level.OBSERVED_REWARD,
                value, 10, NOW.plusHours(8), true, 8, 2, 1);
    }

    private Map<String, OcValueEvidence> evidence(String templateName, BigDecimal value,
                                                  OcValueEvidence.Level level) {
        return Map.of(OcPlanningSnapshot.ocKey(8, templateName),
                new OcValueEvidence(level, value, 10, NOW.plusHours(8), true, 8, 2, 1));
    }

    @Test
    @DisplayName("延迟红线前置进前沿搜索：h=3时超过红线的大向量被淘汰但自然左移找到(4,3)")
    void shouldFindLeftShiftedFrontierWhenLargestVectorBreachesDelayRedLine() {
        when(scheduler.simulate(any(), anyList(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    List<CandidateRoot> roots = invocation.getArgument(1);
                    Duration allowedPause = invocation.getArgument(2);
                    long normalCount = roots.stream().filter(root ->
                            root.obligation().key().startsWith("tpl:")).count();
                    long highCount = roots.stream().filter(root ->
                            root.obligation().key().startsWith("chain:")).count();
                    if (roots.isEmpty()) {
                        return feasibleResult(NOW.plusHours(1));
                    }
                    if (highCount == 0) {
                        return normalCount <= 6 ? feasibleResult(NOW.plusHours(2))
                                : infeasibleResult();
                    }
                    if (allowedPause.isZero()
                            || allowedPause.equals(Duration.ofHours(6))) {
                        return infeasibleResult();
                    }
                    if (highCount <= 2) {
                        return pausedResult(Duration.ofHours(12), Duration.ZERO, 1,
                                NOW.plusHours(2));
                    }
                    if (highCount == 3 && normalCount <= 4) {
                        return pausedResult(Duration.ofHours(12), Duration.ZERO, 1,
                                NOW.plusHours(2));
                    }
                    if (highCount == 3) {
                        return pausedResult(Duration.ofHours(12), Duration.ofHours(13), 1,
                                NOW.plusHours(2));
                    }
                    return infeasibleResult();
                });

        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = search(mixedRequest(),
                mixedEvidence(), 7);

        assertTrue(hasCandidate(outcome, 4, 3),
                "大向量(6,3)超出12小时延迟红线后，前沿必须自然左移并保留高阶拉满的(4,3)");
        assertFalse(hasCandidate(outcome, 5, 3), "(5,3)已超出12小时延迟红线不得入安全候选");
        assertFalse(hasCandidate(outcome, 6, 3), "(6,3)已超出12小时延迟红线不得入安全候选");
    }

    @Test
    @DisplayName("A2基线：现状需6小时可恢复停转时保守回落0，均衡与收益放行不恶化现状延迟的正向量")
    void shouldUseRecoveryBaselineForBalancedAndProfitButKeepConservativeZero() {
        when(scheduler.simulate(any(), anyList(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    List<CandidateRoot> roots = invocation.getArgument(1);
                    Duration allowedPause = invocation.getArgument(2);
                    if (allowedPause.isZero()) {
                        return infeasibleResult();
                    }
                    if (roots.isEmpty()) {
                        return pausedResult(Duration.ofHours(6), Duration.ofHours(2), 10,
                                NOW.plusHours(10));
                    }
                    if (roots.size() == 1) {
                        return pausedResult(Duration.ofHours(6), Duration.ofHours(2), 2,
                                NOW.plusHours(8));
                    }
                    if (roots.size() == 2) {
                        return pausedResult(Duration.ofHours(6), Duration.ofHours(5), 2,
                                NOW.plusHours(8));
                    }
                    return infeasibleResult();
                });
        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = search(request("Alpha"),
                evidence("Alpha", BigDecimal.valueOf(100),
                        OcValueEvidence.Level.OBSERVED_REWARD));

        assertNull(outcome.zeroPauseBaseline(), "现状需要2小时可恢复停转时不存在零停转基线");
        assertNotNull(outcome.recoveryBaseline(), "必须以(0,0)现状可恢复停转态作为A2对照基准");
        assertEquals(new OcRefreshVector(0, 0), outcome.recoveryBaseline().vector());
        assertTrue(outcome.recoveryBaselineComparable());
        SafeCandidate improved = candidate(outcome, 1, 0);
        SafeCandidate worsenedDelay = candidate(outcome, 2, 0);
        assertTrue(improved.balancedPauseCandidateEligible());
        assertTrue(improved.pauseCandidateStrictlyBetterThanBaseline());
        assertFalse(worsenedDelay.balancedPauseCandidateEligible(),
                "A2下既有义务延迟由2小时恶化到5小时不得通过均衡准入");
        assertFalse(worsenedDelay.pauseCandidateStrictlyBetterThanBaseline(),
                "A2下既有义务延迟恶化的正向量不得通过收益准入");

        OcRefreshModeSelector selector = new OcRefreshModeSelector();
        OcRefreshSafetyResult safety = new OcRefreshSafetyResult(
                assessment(), outcome.candidates(), false, 1L, OcSearchTelemetry.empty(),
                List.of(), outcome.zeroPauseBaseline(), outcome.baselineComparable(),
                outcome.recoveryBaseline(), outcome.recoveryBaselineComparable());
        assertEquals(new OcRefreshVector(0, 0), selector.select(safety, OcPlanMode.CONSERVATIVE));
        assertEquals(new OcRefreshVector(1, 0), selector.select(safety, OcPlanMode.BALANCED));
        assertEquals(new OcRefreshVector(1, 0), selector.select(safety, OcPlanMode.PROFIT));
    }

    @Test
    @DisplayName("最坏金额聚合对组合顺序无依赖：有金额、null、有金额仍必须输出null")
    void shouldKeepNullMonetaryValueForAmountNullAmountSequence() {
        when(scheduler.simulate(any(), anyList(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> feasibleResult(NOW.plusHours(2)));
        Map<String, OcValueEvidence> evidenceByTemplate = Map.of(
                OcPlanningSnapshot.ocKey(8, "Alpha"), evidenceEntry(BigDecimal.valueOf(100)),
                OcPlanningSnapshot.ocKey(8, "Beta"),
                new OcValueEvidence(OcValueEvidence.Level.PRIOR_ONLY, null, 10,
                        NOW.plusHours(8), true, 8, 2, 1),
                OcPlanningSnapshot.ocKey(8, "Gamma"), evidenceEntry(BigDecimal.valueOf(100)));
        OcRefreshVectorSearcher searcher = new OcRefreshVectorSearcher(1, scheduler);

        OcRefreshVectorSearcher.OcVectorSearchOutcome outcome = searcher.search(
                threeTemplateRequest(), evidenceByTemplate,
                System.nanoTime() + Duration.ofSeconds(5).toNanos(),
                OcProofWindow.valid(NOW.plusDays(1)));

        assertNull(candidate(outcome, 1, 0).timelineValue().monetaryValue(),
                "任一代表组合缺失金额时，后续有金额组合不得恢复整体金额");
    }

    private OcRefreshSafetyResult selectorResult(
            OcRefreshVectorSearcher.OcVectorSearchOutcome outcome) {
        return new OcRefreshSafetyResult(assessment(), outcome.candidates(), false, 1L,
                OcSearchTelemetry.empty(), List.of(), outcome.zeroPauseBaseline(),
                outcome.baselineComparable());
    }

    private OcTimelineSafetyAssessment assessment() {
        return new OcTimelineSafetyAssessment(
                OcConfigurationStatusEnum.VALID, OcProofStatusEnum.PROVEN_SAFE, Set.of(),
                false, Set.of(), List.of(), null, null);
    }

    private OcRefreshVectorSearcher.OcVectorSearchOutcome search(
            OcRefreshSafetyRequest request, Map<String, OcValueEvidence> evidence,
            int maxSearch) {
        OcRefreshVectorSearcher searcher = new OcRefreshVectorSearcher(maxSearch, scheduler);
        return searcher.search(request, evidence,
                System.nanoTime() + Duration.ofSeconds(5).toNanos(),
                OcProofWindow.valid(NOW.plusDays(1)));
    }

    private OcRefreshSafetyRequest mixedRequest() {
        OcPlanSlot slot = new OcPlanSlot("Worker#1", "Worker", 60, 1, null);
        OcTeamDemand normal = new OcTeamDemand(0L, "Normal", 8, null,
                NOW.plusDays(7), false, List.of(slot), Set.of(), Set.of());
        OcTeamDemand root = new OcTeamDemand(0L, "Root", 8, null,
                NOW.plusDays(7), true, List.of(slot), Set.of(), Set.of());
        OcTeamDemand child = new OcTeamDemand(0L, "Child", 9, null,
                null, true, List.of(slot), Set.of(), Set.of());
        return new OcRefreshSafetyRequest(List.of(), Set.of(), List.of(), Map.of(),
                List.of(normal), List.of(List.of(root, child)), NOW);
    }

    private Map<String, OcValueEvidence> mixedEvidence() {
        return Map.of(
                OcPlanningSnapshot.ocKey(8, "Normal"),
                evidenceEntry(BigDecimal.valueOf(100)),
                "chain:" + OcPlanningSnapshot.ocKey(8, "Root"),
                evidenceEntry(BigDecimal.valueOf(500)));
    }

    private OcRefreshSafetyRequest threeTemplateRequest() {
        OcPlanSlot slot = new OcPlanSlot("Worker#1", "Worker", 60, 1, null);
        List<OcTeamDemand> templates = Stream.of("Alpha", "Beta", "Gamma")
                .map(name -> new OcTeamDemand(0L, name, 8, null,
                        NOW.plusDays(7), false, List.of(slot), Set.of(), Set.of()))
                .toList();
        return new OcRefreshSafetyRequest(List.of(), Set.of(), List.of(), Map.of(),
                templates, List.of(), NOW);
    }

    private boolean hasCandidate(OcRefreshVectorSearcher.OcVectorSearchOutcome outcome,
                                 int normal, int high) {
        return outcome.candidates().stream()
                .anyMatch(item -> item.vector().equals(new OcRefreshVector(normal, high)));
    }

    private SimulationResult pausedResult(Duration maxNewPause, Duration existingDelay,
                                          int memberDays, LocalDateTime completionAt) {
        List<OcTimelineEvent> events = List.of(new OcTimelineEvent(completionAt,
                OcTimelineEvent.EventType.COMPLETION_RELEASE, "stub"));
        return new SimulationResult(true, false, false, false,
                new OcTimelineEventScheduler.LiquidityProof(List.of(), List.of(), true),
                List.of(), events, maxNewPause, false, false,
                new OcTimelineValueSummary(null, memberDays, maxNewPause, existingDelay,
                        false, completionAt, 8, 2, 1,
                        OcValueEvidence.Level.OBSERVED_REWARD));
    }

    private SafeCandidate candidate(OcRefreshVectorSearcher.OcVectorSearchOutcome outcome,
                                    int normal, int high) {
        Optional<SafeCandidate> found = outcome.candidates().stream()
                .filter(item -> item.vector().equals(new OcRefreshVector(normal, high)))
                .findFirst();
        return found.orElseThrow(() ->
                new AssertionError("缺少候选 " + normal + "," + high));
    }

    private boolean twoBeta(List<CandidateRoot> roots) {
        return roots.size() == 2 && roots.stream().allMatch(root ->
                root.obligation().demand().ocName().equals("Beta"));
    }

    private boolean twoAlpha(List<CandidateRoot> roots) {
        return roots.size() == 2 && roots.stream().allMatch(root ->
                root.obligation().demand().ocName().equals("Alpha"));
    }

    private boolean mixed(List<CandidateRoot> roots) {
        return roots.size() == 2 && roots.stream()
                .map(root -> root.obligation().demand().ocName()).distinct().count() == 2;
    }

    private SimulationResult feasibleResult(LocalDateTime completionAt) {
        return feasibleResult(completionAt, false);
    }

    private SimulationResult feasibleResult(LocalDateTime completionAt,
                                            boolean avoidableExpiryPressure) {
        List<OcTimelineEvent> events = completionAt == null ? List.of()
                : List.of(new OcTimelineEvent(completionAt,
                OcTimelineEvent.EventType.COMPLETION_RELEASE, "stub"));
        return new SimulationResult(true, false, false, false,
                new OcTimelineEventScheduler.LiquidityProof(List.of(), List.of(), true),
                List.of(), events, Duration.ZERO, false, false,
                new OcTimelineValueSummary(null, 10, Duration.ZERO, Duration.ZERO,
                        avoidableExpiryPressure, completionAt, 8, 2, 1,
                        OcValueEvidence.Level.OBSERVED_REWARD));
    }

    private SimulationResult profitResult(Duration existingDelay, int memberDays,
                                          LocalDateTime completionAt) {
        List<OcTimelineEvent> events = List.of(new OcTimelineEvent(completionAt,
                OcTimelineEvent.EventType.COMPLETION_RELEASE, "stub"));
        return new SimulationResult(true, false, false, false,
                new OcTimelineEventScheduler.LiquidityProof(List.of(), List.of(), true),
                List.of(), events, Duration.ofHours(12), false, false,
                new OcTimelineValueSummary(null, memberDays, Duration.ofHours(12),
                        existingDelay, true, completionAt, 8, 2, 1,
                        OcValueEvidence.Level.OBSERVED_REWARD));
    }

    private SimulationResult feasibleResultWithAlternativesCap(LocalDateTime completionAt) {
        List<OcTimelineEvent> events = List.of(new OcTimelineEvent(completionAt,
                OcTimelineEvent.EventType.COMPLETION_RELEASE, "stub"));
        return new SimulationResult(true, false, false, false,
                new OcTimelineEventScheduler.LiquidityProof(List.of(), List.of(), true),
                List.of(), events, Duration.ofHours(12), false, true,
                new OcTimelineValueSummary(null, 0, Duration.ofHours(12), Duration.ZERO,
                        true, completionAt, 8, 2, 1,
                        OcValueEvidence.Level.OBSERVED_REWARD));
    }

    private SimulationResult infeasibleResult() {
        return new SimulationResult(false, false, false, false,
                new OcTimelineEventScheduler.LiquidityProof(List.of(), List.of(), true),
                List.of(), List.of(), Duration.ZERO, false, false,
                new OcTimelineValueSummary(null, 0, Duration.ZERO, Duration.ZERO,
                        false, null, 0, 0, 1, OcValueEvidence.Level.INSUFFICIENT));
    }
}
