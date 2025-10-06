package com.ticketflow.core;


/**
 * 防重复执行业务名常量——集中管理 @RepeatExecuteLimit 中使用的 name 值。
 * <p>
 * 下沉至 ticketflow-common，使底层 ticketflow-redisson-framework 只提供通用幂等机制而不耦合具体业务常量。
 */
public class RepeatExecuteLimitConstants {

    public static final String CREATE_PROGRAM_ORDER = "create_program_order";

    public static final String CANCEL_PROGRAM_ORDER = "cancel_program_order";

    public static final String CREATE_PROGRAM_ORDER_MQ = "create_program_order_mq";

    public static final String PAY_OR_CANCEL_PROGRAM_ORDER = "pay_or_cancel_program_order";

    public static final String REDUCE_REMAIN_NUMBER = "reduce_remain_number";
}
