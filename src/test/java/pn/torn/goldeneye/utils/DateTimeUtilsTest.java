package pn.torn.goldeneye.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 时间工具类测试。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.29
 */
@DisplayName("时间工具类测试")
class DateTimeUtilsTest {

    @Test
    @DisplayName("nowDateTime返回东八区当前时间")
    void nowDateTime_returnsCurrentEastEightZoneDateTime() {
        LocalDateTime before = LocalDateTime.now(DateTimeUtils.DEFAULT_ZONE);
        LocalDateTime actual = DateTimeUtils.nowDateTime();
        LocalDateTime after = LocalDateTime.now(DateTimeUtils.DEFAULT_ZONE);

        assertFalse(actual.isBefore(before), "当前时间不得早于调用前采样时间");
        assertFalse(actual.isAfter(after), "当前时间不得晚于调用后采样时间");
    }

    @Test
    @DisplayName("nowDate返回东八区当前日期")
    void nowDate_returnsCurrentEastEightZoneDate() {
        LocalDate before = LocalDate.now(DateTimeUtils.DEFAULT_ZONE);
        LocalDate actual = DateTimeUtils.nowDate();
        LocalDate after = LocalDate.now(DateTimeUtils.DEFAULT_ZONE);

        assertFalse(actual.isBefore(before), "当前日期不得早于调用前采样日期");
        assertFalse(actual.isAfter(after), "当前日期不得晚于调用后采样日期");
    }

    @Test
    @DisplayName("betweenMillis返回正向毫秒差")
    void betweenMillis_positiveDuration_returnsPositiveMillis() {
        LocalDateTime start = LocalDateTime.of(2026, 12, 29, 10, 0, 0);
        LocalDateTime end = start.plusSeconds(90);

        assertEquals(90_000L, DateTimeUtils.betweenMillis(start, end));
    }

    @Test
    @DisplayName("betweenMillis相同时间返回零")
    void betweenMillis_sameTime_returnsZero() {
        LocalDateTime time = LocalDateTime.of(2026, 12, 29, 10, 0, 0);

        assertEquals(0L, DateTimeUtils.betweenMillis(time, time));
    }

    @Test
    @DisplayName("betweenMillis结束早于起始返回负毫秒差")
    void betweenMillis_negativeDuration_returnsNegativeMillis() {
        LocalDateTime start = LocalDateTime.of(2026, 12, 29, 10, 0, 0);
        LocalDateTime end = start.minusSeconds(90);

        assertEquals(-90_000L, DateTimeUtils.betweenMillis(start, end));
    }
}
