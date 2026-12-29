package pn.torn.goldeneye.torn.service.stocks.alert.market;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.utils.DateTimeUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 股票市场时间组件测试。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.29
 */
@DisplayName("股票市场时间组件测试")
class StockMarketClockTest {

    private StockMarketClock fixedClock() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-29T02:07:45Z"), DateTimeUtils.DEFAULT_ZONE);
        return new StockMarketClock(clock);
    }

    @Test
    @DisplayName("now返回固定时钟对应的东八区时间")
    void now_returnsFixedEastEightZoneDateTime() {
        LocalDateTime actual = fixedClock().now();

        assertEquals(LocalDateTime.of(2026, 12, 29, 10, 7, 45), actual);
    }

    @Test
    @DisplayName("today返回固定时钟对应的东八区日期")
    void today_returnsFixedEastEightZoneDate() {
        LocalDate actual = fixedClock().today();

        assertEquals(LocalDate.of(2026, 12, 29), actual);
    }

    @Test
    @DisplayName("lastEndedNaturalDay返回当前自然日前一天")
    void lastEndedNaturalDay_returnsPreviousNaturalDay() {
        LocalDate actual = fixedClock().lastEndedNaturalDay();

        assertEquals(LocalDate.of(2026, 12, 28), actual);
    }

    @Test
    @DisplayName("summaryDate返回发送日前一自然日")
    void summaryDate_returnsPreviousNaturalDay() {
        LocalDate actual = fixedClock().summaryDate();

        assertEquals(LocalDate.of(2026, 12, 28), actual);
    }

    @Test
    @DisplayName("currentEndedBucket返回最近一个已结束的15分钟桶")
    void currentEndedBucket_alignsToPreviousEndedQuarterHour() {
        LocalDateTime actual = fixedClock().currentEndedBucket();

        assertEquals(LocalDateTime.of(2026, 12, 29, 9, 45), actual);
    }

    @Test
    @DisplayName("无参构造器返回当前东八区时间")
    void noArgConstructor_returnsCurrentEastEightZoneTime() {
        LocalDateTime before = LocalDateTime.now(DateTimeUtils.DEFAULT_ZONE);
        StockMarketClock clock = new StockMarketClock();
        LocalDateTime actualTime = clock.now();
        LocalDate actualDate = clock.today();
        LocalDateTime after = LocalDateTime.now(DateTimeUtils.DEFAULT_ZONE);

        assertFalse(actualTime.isBefore(before), "当前时间不得早于调用前采样时间");
        assertFalse(actualTime.isAfter(after), "当前时间不得晚于调用后采样时间");
        assertFalse(actualDate.isBefore(before.toLocalDate()), "当前日期不得早于调用前采样日期");
        assertFalse(actualDate.isAfter(after.toLocalDate()), "当前日期不得晚于调用后采样日期");
    }
}
