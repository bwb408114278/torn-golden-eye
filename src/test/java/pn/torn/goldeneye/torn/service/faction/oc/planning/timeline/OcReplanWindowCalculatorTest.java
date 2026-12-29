package pn.torn.goldeneye.torn.service.faction.oc.planning.timeline;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcPlanReasonCodeEnum;
import pn.torn.goldeneye.torn.model.faction.crime.planning.OcReplanWindow;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 重新评估窗口计算器测试。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.08.15
 */
@DisplayName("重新评估窗口计算")
class OcReplanWindowCalculatorTest {
    private final OcReplanWindowCalculator calculator = new OcReplanWindowCalculator();
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 8, 1, 8, 0);

    @Test
    @DisplayName("最晚重评估时间应按业务边界提前30分钟")
    void shouldApplyThirtyMinuteLeadToBusinessBoundary() {
        OcReplanWindow window = calculator.calculate(NOW,
                List.of(NOW.plusHours(8)),
                List.of(NOW.plusHours(10)));

        assertEquals(NOW.plusHours(8), window.nextReplanAt());
        assertEquals(NOW.plusHours(10).minusMinutes(30), window.latestReplanAt());
    }

    @Test
    @DisplayName("边界减提前量不晚于快照时应立即重评估")
    void shouldRequireImmediateReplanWhenBoundaryTooClose() {
        OcReplanWindow window = calculator.calculate(NOW,
                List.of(NOW.plusHours(8)),
                List.of(NOW.plusMinutes(20)));

        assertEquals(NOW, window.nextReplanAt());
        assertEquals(NOW, window.latestReplanAt());
        assertTrue(window.reasonCodes().contains(OcPlanReasonCodeEnum.REPLAN_REQUIRED_NOW));
    }

    @Test
    @DisplayName("最早事件晚于未来最晚边界时只截断到最晚边界且不误加立即重评估原因码")
    void shouldClampNextReplanToLatestBoundary() {
        OcReplanWindow window = calculator.calculate(NOW,
                List.of(NOW.plusHours(9)),
                List.of(NOW.plusHours(5)));

        assertEquals(NOW.plusHours(5).minusMinutes(30), window.nextReplanAt());
        assertEquals(NOW.plusHours(5).minusMinutes(30), window.latestReplanAt());
        assertFalse(window.reasonCodes().contains(OcPlanReasonCodeEnum.REPLAN_REQUIRED_NOW),
                "最晚边界仍在未来时只做时间截断，不得误加立即重评估原因码: " + window);
    }

    @Test
    @DisplayName("未来边界截断后窗口仍为未来范围，不触发立即重评估")
    void shouldKeepFutureWindowAfterClampToFutureLatestBoundary() {
        LocalDateTime latest = NOW.plusHours(3);

        OcReplanWindow window = calculator.calculate(NOW,
                List.of(NOW.plusHours(10)),
                List.of(latest.plusMinutes(30)));

        assertEquals(latest, window.nextReplanAt());
        assertEquals(latest, window.latestReplanAt());
        assertTrue(window.reasonCodes().isEmpty(), window.reasonCodes().toString());
    }

    @Test
    @DisplayName("随机结果变化时应输出立即重评估窗口")
    void shouldReturnImmediateWindowWhenRandomOutcomeChanged() {
        OcReplanWindow window = calculator.immediateReplan(NOW);

        assertEquals(NOW, window.nextReplanAt());
        assertEquals(NOW, window.latestReplanAt());
        assertTrue(window.reasonCodes().contains(OcPlanReasonCodeEnum.RANDOM_OUTCOME_CHANGED));
    }

    @Test
    @DisplayName("没有建议事件但有未来业务边界时回退到最晚时间")
    void shouldFallbackToLatestWhenNoAdviceChangeEvent() {
        OcReplanWindow window = calculator.calculate(NOW,
                List.of(), List.of(NOW.plusHours(10)));

        assertEquals(NOW.plusHours(10).minusMinutes(30), window.nextReplanAt());
        assertEquals(NOW.plusHours(10).minusMinutes(30), window.latestReplanAt());
    }

    @Test
    @DisplayName("没有未来事件和边界时回退到当前时间")
    void shouldFallbackToNowWhenNoEventAndNoBoundary() {
        OcReplanWindow window = calculator.calculate(NOW, List.of(), List.of());

        assertEquals(NOW, window.nextReplanAt());
        assertEquals(NOW, window.latestReplanAt());
    }
}
