package pn.torn.goldeneye.torn.service.faction.oc.planning.timeline;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.torn.service.faction.oc.planning.timeline.OcTimelineStatePruner.DominanceDimensions;

import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 时间线搜索状态裁剪器测试。聚焦支配判定的剩余义务签名等价、稀缺岗位覆盖要求
 * 以及超束宽按质量保留Top-K继续推进的语义。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
@DisplayName("时间线搜索状态裁剪")
class OcTimelineStatePrunerTest {
    private static final int BEAM_WIDTH = OcSearchBudgetLimits.WIDE_BEAM_WIDTH;
    private final OcTimelineStatePruner pruner = new OcTimelineStatePruner();

    /**
     * 测试用状态元组。
     */
    private record State(int scheduled, int anchors, long pauseNanos, long availabilitySum,
                         String remainingSignature, long scarceSlotCoverage) {
    }

    @Test
    @DisplayName("应移除被支配的状态")
    void shouldRemoveDominatedStates() {
        State dominated = new State(2, 1, 100, 50, "oc:1", 3);
        State dominant = new State(3, 2, 100, 50, "oc:1", 3);

        OcTimelineStatePruner.PruneResult<State> result = pruner.prune(
                List.of(dominated, dominant), dimensions(), BEAM_WIDTH);

        assertEquals(List.of(dominant), result.kept());
        assertFalse(result.truncated());
    }

    @Test
    @DisplayName("互不支配的状态应全部保留")
    void shouldKeepAllNonDominatedStates() {
        State moreScheduled = new State(3, 1, 100, 80, "oc:1", 3);
        State earlierRelease = new State(2, 1, 100, 50, "oc:1", 3);

        OcTimelineStatePruner.PruneResult<State> result = pruner.prune(
                List.of(moreScheduled, earlierRelease), dimensions(), BEAM_WIDTH);

        assertEquals(2, result.kept().size());
        assertFalse(result.truncated());
    }

    @Test
    @DisplayName("剩余义务签名不同时不得仅凭可用时间合计相等判定支配")
    void shouldNotDominateWhenRemainingSignaturesDiffer() {
        State fewerObligations = new State(3, 1, 100, 50, "oc:1", 3);
        State moreObligations = new State(2, 1, 100, 50, "oc:1|oc:2", 3);

        OcTimelineStatePruner.PruneResult<State> result = pruner.prune(
                List.of(fewerObligations, moreObligations), dimensions(), BEAM_WIDTH);

        assertEquals(2, result.kept().size(), "剩余义务不同的状态互不支配，必须全部保留");
        assertFalse(result.truncated());
    }

    @Test
    @DisplayName("稀缺岗位覆盖不同时同签名状态不得错误支配剪枝")
    void shouldNotDominateWhenScarceSlotCoverageDiffers() {
        State wideCoverage = new State(2, 1, 100, 50, "oc:1", 5);
        State narrowCoverage = new State(3, 1, 100, 50, "oc:1", 1);

        OcTimelineStatePruner.PruneResult<State> result = pruner.prune(
                List.of(narrowCoverage, wideCoverage), dimensions(), BEAM_WIDTH);

        assertEquals(2, result.kept().size(), "稀缺岗位覆盖不同的状态互不支配，必须全部保留");
        assertFalse(result.truncated());
    }

    @Test
    @DisplayName("超出束宽时应按已排程降序、停转升序等质量顺序保留Top-K并暴露束宽裁剪标记")
    void shouldKeepTopQualityStatesWhenBeamWidthExceeded() {
        State best = new State(9, 1, 10, 90, "sig:best", 3);
        State sameScheduledLessPause = new State(8, 1, 20, 80, "sig:a", 3);
        State sameScheduledMoreCoverage = new State(8, 1, 20, 70, "sig:b", 5);
        State sameCoverageEarlierAvailability = new State(8, 1, 20, 60, "sig:c", 5);
        State sameAvailabilityMoreAnchors = new State(8, 2, 20, 60, "sig:d", 5);
        State fifth = new State(7, 1, 5, 10, "sig:e", 9);
        State sixth = new State(6, 1, 5, 10, "sig:f", 9);
        State seventh = new State(5, 1, 5, 10, "sig:g", 9);
        State eighth = new State(4, 1, 5, 10, "sig:h", 9);
        State worst = new State(3, 1, 5, 10, "sig:i", 9);
        List<State> states = List.of(worst, eighth, seventh, sixth, fifth,
                sameCoverageEarlierAvailability, sameScheduledMoreCoverage, sameScheduledLessPause,
                sameAvailabilityMoreAnchors, best);

        OcTimelineStatePruner.PruneResult<State> result = pruner.prune(states, dimensions(), 8);

        assertTrue(result.truncated(), "超出束宽只表示发生质量裁剪，不等于搜索预算截断");
        assertEquals(8, result.kept().size());
        assertTrue(result.kept().contains(best));
        assertTrue(result.kept().contains(sameAvailabilityMoreAnchors));
        assertFalse(result.kept().contains(worst));
        assertEquals(best, result.kept().getFirst(), "已排程数量最多的状态必须排在最前");
        List<State> expectedTop = List.of(best, sameAvailabilityMoreAnchors,
                sameCoverageEarlierAvailability, sameScheduledMoreCoverage,
                sameScheduledLessPause, fifth, sixth, seventh);
        assertEquals(expectedTop, result.kept());
        Comparator<State> quality = Comparator.comparingInt(State::scheduled).reversed();
        assertEquals(expectedTop.getFirst(), result.kept().stream().min(quality).orElseThrow());
    }

    /**
     * 构造测试用支配维度。
     *
     * @return 支配维度
     */
    private DominanceDimensions<State> dimensions() {
        return new DominanceDimensions<>(State::scheduled, State::anchors,
                State::pauseNanos, State::availabilitySum, State::remainingSignature,
                State::scarceSlotCoverage);
    }
}
