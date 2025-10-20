package com.ticketflow.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.text.SimpleDateFormat;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertTrue;

class DateUtilsTest {

    private static final long SECOND_MILLIS = 1000L;

    private TimeZone originalTimeZone;

    @BeforeEach
    void saveDefaultTimeZone() {
        originalTimeZone = TimeZone.getDefault();
    }

    @AfterEach
    void restoreDefaultTimeZone() {
        TimeZone.setDefault(originalTimeZone);
    }

    @Test
    void now_underUtcJvm_returnsCurrentInstant() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));

        long expected = (System.currentTimeMillis() / SECOND_MILLIS) * SECOND_MILLIS;

        long diff = Math.abs(DateUtils.now().getTime() - expected);
        assertTrue(diff < 1500L, "now() 偏离当前时刻 " + diff + "ms");
    }

    @Test
    void now_underShanghaiJvm_returnsCurrentInstant() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));

        long expected = (System.currentTimeMillis() / SECOND_MILLIS) * SECOND_MILLIS;

        long diff = Math.abs(DateUtils.now().getTime() - expected);
        assertTrue(diff < 1500L, "now() 偏离当前时刻 " + diff + "ms");
    }

    @Test
    void now_returnsBeijingWallClock_underUtcJvm() throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));

        SimpleDateFormat beijingFormat = new SimpleDateFormat(DateUtils.FORMAT_SECOND);
        beijingFormat.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));

        String beijingWall = beijingFormat.format(DateUtils.now());
        long expected = (System.currentTimeMillis() / SECOND_MILLIS) * SECOND_MILLIS;
        long actual = beijingFormat.parse(beijingWall).getTime();
        long diff = Math.abs(actual - expected);
        assertTrue(diff < 1500L, "now() 北京时间读数偏离当前时刻 " + diff + "ms");
    }
}