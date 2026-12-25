package com.ticketflow.program.service.enums;

/**
 * 节目时间筛选类型。定义节目时间维度的查询分类。
 */
public class ProgramTimeType {

    /** 全部 */
    public static final int ALL = 0;

    /** 今天 */
    public static final int TODAY = 1;
    /** 明天 */
    public static final int TOMORROW = 2;
    /** 一周内（从今天起 7 天，不是自然周） */
    public static final int WEEK = 3;
    /** 本月 */
    public static final int MONTH = 4;
    /** 按日历日期选择 */
    public static final int CALENDAR = 5;

}
