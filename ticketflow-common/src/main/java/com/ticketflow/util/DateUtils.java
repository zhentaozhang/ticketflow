package com.ticketflow.util;

import lombok.extern.slf4j.Slf4j;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Calendar;
import java.util.Date;
import java.util.Objects;
import java.util.SimpleTimeZone;
import java.util.TimeZone;

/**
 * 日期时间工具类。
 * 提供日期加减/格式化/时间戳转换等方法。
 */
@Slf4j
public class DateUtils {

    /** 显示到日期 */
    public static final String FORMAT_DATE = "yyyy-MM-dd";
    /** 显示到秒 */
    public static final String FORMAT_SECOND = "yyyy-MM-dd HH:mm:ss";

    /**
     * 北京时区（东八区，无夏令时）。
     */
    private static final ZoneId BEIJING_ZONE_ID = ZoneId.of("Asia/Shanghai");
    private static final TimeZone BEIJING_TIME_ZONE = TimeZone.getTimeZone(BEIJING_ZONE_ID);

    private static final DateTimeFormatter DATE_FORMATTER =
            DateTimeFormatter.ofPattern(FORMAT_DATE).withZone(BEIJING_ZONE_ID);
    private static final DateTimeFormatter SECOND_FORMATTER =
            DateTimeFormatter.ofPattern(FORMAT_SECOND).withZone(BEIJING_ZONE_ID);

    /**
     * 获取指定时间格式化器
     *
     * @param formatStyle 时间格式
     * @return 时间格式化器
     */
    private static SimpleDateFormat getSimpleDateFormat(String formatStyle) {
        return new SimpleDateFormat(formatStyle);
    }

    /**
     * 将 Date 格式时间转化为指定格式时间
     *
     * @param date        Date 格式时间
     * @param formatStyle 转化指定格式（如: yyyy-MM-dd HH:mm:ss）
     * @return 转化格式时间
     */
    public static String format(Date date, String formatStyle) {
        if (Objects.isNull(date)) {
            return "";
        }
        if (FORMAT_SECOND.equals(formatStyle)) {
            return SECOND_FORMATTER.format(date.toInstant());
        }
        if (FORMAT_DATE.equals(formatStyle)) {
            return DATE_FORMATTER.format(date.toInstant());
        }
        return getSimpleDateFormat(formatStyle).format(date);
    }

    /**
     * 将 Date 格式时间转化为 yyyy-MM-dd HH:mm:ss 格式时间
     *
     * @param date Date 格式时间
     * @return yyyy-MM-dd HH:mm:ss 格式时间（如：2022-06-17 16:06:17）
     */
    public static String formatDateTime(Date date) {
        return format(date, FORMAT_SECOND);
    }

    /**
     * 获取当前时间（精度对齐到秒，与 FORMAT_SECOND 保持一致）。
     */
    public static Date now() {
        long epochSecond = System.currentTimeMillis() / 1000L;
        return new Date(epochSecond * 1000L);
    }

    /**
     * 获取北京当前时间（指定格式截断）。
     */
    public static Date now(String format) {
        if (FORMAT_SECOND.equals(format)) {
            return now();
        }
        if (FORMAT_DATE.equals(format)) {
            Instant startOfDay = Instant.now().atZone(BEIJING_ZONE_ID).toLocalDate()
                    .atStartOfDay(BEIJING_ZONE_ID).toInstant();
            return Date.from(startOfDay);
        }
        return parse(getFormatedDateString(8, format), format, BEIJING_TIME_ZONE);
    }

    /**
     * 将时间戳转化为日期
     *
     * @param timestamp 时间戳
     * @return 日期
     */
    public static Date parse(Long timestamp) {
        return new Date(timestamp);
    }

    /**
     * 将字符串格式时间转化为 Date 格式时间
     *
     * @param dateString  字符串时间（如：2022-06-17 16:06:17）
     * @param formatStyle 格式内容
     * @return Date 格式时间
     */
    public static Date parse(String dateString, String formatStyle) {
        String s = getString(dateString);
        if (s.isEmpty()) {
            return null;
        }
        try {
            return getSimpleDateFormat(formatStyle).parse(dateString);
        } catch (ParseException e) {
            log.warn("parse date failed, dateString:{}, formatStyle:{}", dateString, formatStyle, e);
            return null;
        }
    }

    /**
     * 将字符串格式时间转化为 Date 格式时间（指定时区）
     *
     * @param dateString  字符串时间（如：2022-06-17 16:06:17）
     * @param formatStyle 格式内容
     * @param timeZone    解析使用的时区
     * @return Date 格式时间
     */
    private static Date parse(String dateString, String formatStyle, TimeZone timeZone) {
        String s = getString(dateString);
        if (s.isEmpty()) {
            return null;
        }
        try {
            SimpleDateFormat sdf = getSimpleDateFormat(formatStyle);
            sdf.setTimeZone(timeZone);
            return sdf.parse(dateString);
        } catch (ParseException e) {
            log.warn("parse date failed, dateString:{}, formatStyle:{}", dateString, formatStyle, e);
            return null;
        }
    }

    /**
     * 获取字符串有效内容
     *
     * @param s 字符串
     * @return 有效内容
     */
    private static String getString(String s) {
        return Objects.isNull(s) ? "" : s.trim();
    }

    /**
     * 日期变更
     *
     * @param date   指定日期
     * @param field  变更属性（如变更年份，则该值为 Calendar.DAY_OF_YEAR）
     * @param amount 变更大小（大于 0 时增加，小于 0 时减少）
     * @return 变更后的日期时间
     */
    public static Date add(Date date, int field, int amount) {
        if (Objects.isNull(date)) {
            return null;
        }
        Calendar calendar = Calendar.getInstance();
        calendar.setTime(date);
        calendar.add(field, amount);
        return calendar.getTime();
    }

    /**
     * 指定日期加减月份
     *
     * @param date  指定日期
     * @param month 变更月份（大于 0 时增加，小于 0 时减少）
     * @return 变更月份后的日期
     */
    public static Date addMonth(Date date, int month) {
        return add(date, Calendar.MONTH, month);
    }

    /**
     * 指定日期加减天数
     *
     * @param date 指定日期
     * @param day  变更天数（大于 0 时增加，小于 0 时减少）
     * @return 变更天数后的日期
     */
    public static Date addDay(Date date, int day) {
        return add(date, Calendar.DAY_OF_YEAR, day);
    }

    /**
     * 指定日期加减星期
     *
     * @param date 指定日期
     * @param week 变更星期数（大于 0 时增加，小于 0 时减少）
     * @return 变更星期数后的日期
     */
    public static Date addWeek(Date date, int week) {
        return add(date, Calendar.WEEK_OF_YEAR, week);
    }

    /**
     * 指定日期加减小时
     *
     * @param date 指定日期时间
     * @param hour 变更小时数（大于 0 时增加，小于 0 时减少）
     * @return 变更小时数后的日期时间
     */
    public static Date addHour(Date date, int hour) {
        return add(date, Calendar.HOUR_OF_DAY, hour);
    }

    /**
     * 指定日期加减分钟
     *
     * @param date   指定日期时间
     * @param minute 变更分钟数（大于 0 时增加，小于 0 时减少）
     * @return 变更分钟数后的日期时间
     */
    public static Date addMinute(Date date, int minute) {
        return add(date, Calendar.MINUTE, minute);
    }

    /**
     * 指定日期加减秒
     *
     * @param date   指定日期时间
     * @param second 变更秒数（大于 0 时增加，小于 0 时减少）
     * @return 变更秒数后的日期时间
     */
    public static Date addSecond(Date date, int second) {
        return add(date, Calendar.SECOND, second);
    }

    /**
     * 获取两个日期相差的秒数
     *
     * @param date1 日期1
     * @param date2 日期2
     * @return 相差秒数（若返回 -1，则至少有一个日期存在为空，此时不能进行比较）
     */
    public static long countBetweenSecond(Date date1, Date date2) {
        if (Objects.isNull(date1) || Objects.isNull(date2)) {
            return -1;
        }
        long diffInMilliseconds = date2.getTime() - date1.getTime();
        return Math.max(0L, diffInMilliseconds / 1000);
    }

    /**
     * timeZoneOffset表示时区，如中国一般使用东八区，因此timeZoneOffset就是8
     *
     * @param timeZoneOffset 时区偏移
     * @param pattern        日期格式
     * @return 格式化后的时间字符串
     */
    public static String getFormatedDateString(float timeZoneOffset, String pattern) {
        int thirteen = 13;
        int minusTwelve = -12;
        if (timeZoneOffset > thirteen || timeZoneOffset < minusTwelve) {
            timeZoneOffset = 0;
        }

        int newTime = (int) (timeZoneOffset * 60 * 60 * 1000);
        TimeZone timeZone;
        String[] ids = TimeZone.getAvailableIDs(newTime);
        if (ids.length == 0) {
            timeZone = TimeZone.getDefault();
        } else {
            timeZone = new SimpleTimeZone(newTime, ids[0]);
        }

        SimpleDateFormat sdf = new SimpleDateFormat(pattern);
        sdf.setTimeZone(timeZone);
        return sdf.format(new Date());
    }
}
