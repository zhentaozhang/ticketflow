package com.ticketflow.constant;


/**
 * 分布式锁业务名常量——集中管理 @ServiceLock 中使用的 name 值。
 * <p>
 * 下沉至 ticketflow-common，使底层 ticketflow-redisson-framework 只提供通用锁机制而不耦合具体业务常量。
 */
public class DistributedLockConstants {

    /**
     * 注册用户
     */
    public static final String REGISTER_USER_LOCK = "d_register_user_lock";

    /**
     * 查看节目
     */
    public static final String GET_PROGRAM_LOCK = "d_get_program_lock";

    /**
     * 查看节目分组
     */
    public static final String GET_PROGRAM_GROUP_LOCK = "d_get_program_group_lock";

    /**
     * 查看节目演出时间
     */
    public static final String GET_PROGRAM_SHOW_TIME_LOCK = "d_get_program_show_time_lock";

    /**
     * 座位
     */
    public static final String SEAT_LOCK = "d_seat_lock";

    /**
     * 查看座位
     */
    public static final String GET_SEAT_LOCK = "d_get_seat_lock";

    /** 自动配座排级索引的读改写锁（按 programId + ticketCategoryId） */
    public static final String PROGRAM_SEAT_INDEX_LOCK = "d_program_seat_index_lock";

    /**
     * 查看票档类型
     */
    public static final String GET_TICKET_CATEGORY_LOCK = "d_get_ticket_category_lock";

    /**
     * 节目类型
     */
    public static final String PROGRAM_CATEGORY_LOCK = "d_program_category_lock";

    /**
     * 余票数量
     */
    public static final String REMAIN_NUMBER_LOCK = "d_remain_number_lock";

    /**
     * 查看余票数量
     */
    public static final String GET_REMAIN_NUMBER_LOCK = "d_get_remain_number_lock";

    /**
     * 修改订单状态
     */
    public static final String UPDATE_ORDER_STATUS_LOCK = "update_order_status_lock";

    /**
     * 交易状态检查
     */
    public static final String TRADE_CHECK = "d_trade_check_lock";

    /**
     * 库存对账任务（多实例互斥：同一轮只让一个实例跑）
     */
    public static final String RECONCILIATION_TASK_LOCK = "d_reconciliation_task_lock";

    /**
     * 支付对账任务（多实例互斥：同一轮只让一个实例跑，否则会重复问渠道）
     */
    public static final String PAYMENT_RECONCILE_TASK_LOCK = "d_payment_reconcile_task_lock";


    /**
     * 节目服务订单创建V2
     */
    public static final String PROGRAM_ORDER_CREATE_V2 = "d_program_order_create_v2_lock";

    /**
     * 支付服务的通用支付
     */
    public static final String COMMON_PAY = "d_common_pay_lock";

    /**
     * 退款状态确认任务（多实例互斥）
     */
    public static final String REFUND_CHECK_TASK_LOCK = "d_refund_check_task_lock";

    /**
     * 未支付超时订单取消对账任务（多实例互斥）
     */
    public static final String UNPAID_ORDER_CANCEL_TASK_LOCK = "d_unpaid_order_cancel_task_lock";

    /**
     * 数据治理任务（清理对账/流水、归档终态订单）。多实例互斥，避免同一批数据被两个实例同时删。
     */
    public static final String DATA_RETENTION_TASK_LOCK = "d_data_retention_task_lock";

    /**
     * 节目对账记录清理任务。与订单库的数据治理任务分开加锁：两者数据源不同，可并行。
     */
    public static final String PROGRAM_RECORD_TASK_CLEAN_LOCK = "d_program_record_task_clean_lock";

    /**
     * 节目 ES 索引失败补偿任务（多实例互斥）。
     */
    public static final String ES_INDEX_RETRY_TASK_LOCK = "d_es_index_retry_task_lock";

    /**
     * 退票在途确认任务：多实例同时确认同一申请会重复调用渠道查询，互斥后只让一个实例推进。
     */
    public static final String REFUND_APPLY_CONFIRM_LOCK = "d_refund_apply_confirm_lock";

    /**
     * 节目数据同步任务（事务外 outbox 重试，多实例互斥）
     */
    public static final String ORDER_PROGRAM_SYNC_TASK_LOCK = "d_order_program_sync_task_lock";

    /**
     * 未支付账单主动查单任务（多实例互斥）
     */
    public static final String PAY_BILL_RECONCILE_TASK_LOCK = "d_pay_bill_reconcile_task_lock";

    /**
     * 消息记录对账任务（多实例互斥）。
     * <p>
     * 与库存对账的 {@link #RECONCILIATION_TASK_LOCK} 是两把不同的锁；
     * 常量名按 {@code d_<任务>_lock} 风格显式区分，避免读代码时误判成同一把。
     */
    public static final String MESSAGE_RECORD_TASK_LOCK = "d_message_record_task_lock";

    /** 已支付订单补票任务（多实例互斥） */
    public static final String TICKET_ISSUE_RECONCILE_LOCK = "d_ticket_issue_reconcile_lock";

    /**
     * 孤儿锁座回收扫描（多实例互斥）。
     * <p>
     * 扫描本身是只读的，但回收动作会 HDEL 流水 + 回滚座位，两个实例同时跑会对同一条流水
     * 做两次回滚判断——虽然回滚是 owner 幂等的，但会白白放大 Redis 与 DB 压力。
     */
    public static final String PROGRAM_RECORD_ORPHAN_SCAN_LOCK = "d_program_record_orphan_scan_lock";

    /** 虚拟排队室 AIMD 调速任务（多实例互斥，避免重复推进放行水位） */
    public static final String WAITING_ROOM_PACE_LOCK = "d_waiting_room_pace_lock";

    /** 候补过期任务（多实例互斥） */
    public static final String WAITLIST_EXPIRE_TASK_LOCK = "d_waitlist_expire_task_lock";
}
