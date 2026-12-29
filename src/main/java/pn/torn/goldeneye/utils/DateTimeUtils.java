package pn.torn.goldeneye.utils;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.TimeUnit;

/**
 * 时间工具类
 *
 * @author Bai
 * @version 1.10.0
 * @since 2025.07.29
 */
@NoArgsConstructor(access = AccessLevel.NONE)
public class DateTimeUtils {
    /**
     * 系统默认时区（东八区，与Torn时间戳转换口径一致）
     */
    public static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Shanghai");
    /**
     * Torn日切换偏移小时数（Torn日在UTC 00:00切换，即北京时间08:00）
     */
    public static final long TORN_DAY_OFFSET_HOURS = 8L;

    public static final DateTimeFormatter YEAR_MONTH_FORMATTER;
    private static final DateTimeFormatter DATE_FORMATTER;
    private static final DateTimeFormatter DATE_TIME_FORMATTER;
    private static final DateTimeFormatter TIME_FORMATTER;

    static {
        DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");
        DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");
        YEAR_MONTH_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM");
    }

    /**
     * 获取东八区业务时区的当前日期时间。
     *
     * @return 东八区当前日期时间
     */
    public static LocalDateTime nowDateTime() {
        return LocalDateTime.now(DEFAULT_ZONE);
    }

    /**
     * 获取东八区业务时区的当前日期。
     *
     * @return 东八区当前日期
     */
    public static LocalDate nowDate() {
        return LocalDate.now(DEFAULT_ZONE);
    }

    /**
     * 计算两个东八区业务时间之间的毫秒差。
     *
     * @param start 起始时间
     * @param end   结束时间
     * @return 结束时间减去起始时间的毫秒数，end早于start时返回负数
     */
    public static long betweenMillis(LocalDateTime start, LocalDateTime end) {
        ZonedDateTime startZoned = start.atZone(DEFAULT_ZONE);
        ZonedDateTime endZoned = end.atZone(DEFAULT_ZONE);
        return Duration.between(startZoned, endZoned).toMillis();
    }

    /**
     * 转换为字符串
     */
    public static String convertToString(LocalDate date) {
        return date.format(DATE_FORMATTER);
    }

    /**
     * 转换为字符串
     */
    public static String convertToString(LocalDateTime datetime) {
        return datetime.format(DATE_TIME_FORMATTER);
    }

    /**
     * 转换时间为时分秒字符串。
     *
     * @param time 时间
     * @return 格式为HH:mm:ss的时间字符串
     */
    public static String convertToString(LocalTime time) {
        return time.format(TIME_FORMATTER);
    }

    /**
     * 转换时间戳为日期时间
     */
    public static LocalDateTime convertToDateTime(Long timestamp) {
        if (timestamp == null) {
            return null;
        }

        final boolean isSeconds = String.valueOf(timestamp).length() <= 10;
        long adjustedTimestamp = isSeconds ? timestamp * 1000 : timestamp;
        Instant instant = Instant.ofEpochMilli(adjustedTimestamp);
        return convertLocalTime(LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
    }

    /**
     * 将Torn时间戳转换为Torn业务日期（Torn日在UTC 00:00切换，即北京时间08:00）。
     *
     * @param timestamp 秒级或毫秒级Unix时间戳
     * @return Torn业务日期；timestamp为null时返回null
     */
    public static LocalDate convertToTornDate(Long timestamp) {
        LocalDateTime dateTime = convertToDateTime(timestamp);
        return dateTime == null ? null : dateTime.minusHours(TORN_DAY_OFFSET_HOURS).toLocalDate();
    }

    /**
     * 转换字符串为日期时间
     */
    public static LocalDateTime convertToDateTime(String datetime) {
        return LocalDateTime.parse(datetime, DATE_TIME_FORMATTER);
    }

    /**
     * 转换字符串为日期
     */
    public static LocalDate convertToDate(String datetime) {
        return LocalDate.parse(datetime, DATE_FORMATTER);
    }

    /**
     * 转换为Instant
     */
    public static Instant convertToInstant(LocalDateTime dateTime) {
        return dateTime.atZone(ZoneId.systemDefault()).toInstant();
    }

    /**
     * 转转为短时间戳
     */
    public static Integer convertToShortTimestamp(LocalDateTime dateTime) {
        return Integer.valueOf(String.valueOf(convertToTimestamp(dateTime) / 1000));
    }

    /**
     * 转转为时间戳
     */
    public static Long convertToTimestamp(LocalDateTime dateTime) {
        return dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /**
     * 转换为当前时区
     */
    public static LocalDateTime convertLocalTime(LocalDateTime dateTime) {
        return dateTime.plusHours(8L);
    }

    /**
     * 获取Torn的当前日期
     */
    public static LocalDate getTornLocalDate() {
        LocalDateTime result = nowDateTime();
        LocalTime tornDaySwitch = LocalTime.MIDNIGHT.plusHours(TORN_DAY_OFFSET_HOURS);
        boolean isTornOldDay = result.toLocalTime().isAfter(LocalTime.MIDNIGHT)
                && result.toLocalTime().isBefore(tornDaySwitch);
        return isTornOldDay ? result.toLocalDate().minusDays(1) : result.toLocalDate();
    }

    /**
     * 至少大于目标区间
     *
     * @param timestamp 时间戳1
     * @param dateTime  时间2
     * @param length    区间长度
     * @param unit      时间单位
     * @return true为大于
     */
    public static boolean isIntervalAtLeast(long timestamp, LocalDateTime dateTime, long length, TimeUnit unit) {
        LocalDateTime targetDateTime = convertToDateTime(timestamp);
        long diffNanos = Math.abs(ChronoUnit.NANOS.between(
                dateTime.atZone(DEFAULT_ZONE), targetDateTime.atZone(DEFAULT_ZONE)));
        return diffNanos > unit.toNanos(length);
    }
}
