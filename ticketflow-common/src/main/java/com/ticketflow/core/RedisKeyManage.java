package com.ticketflow.core;

import lombok.Getter;

/**
 * Redis key 集中注册表（枚举模式）。
 * <p>
 * 下沉至 ticketflow-common，所有业务模块通过此枚举引用 key 模板，配合 RedisKeyBuild 注入环境前缀，
 * 实现多环境 key 隔离，避免底层 ticketflow-redis-tool-framework 反向耦合业务 key。
 */
@Getter
public enum RedisKeyManage {

    USER_LOGIN("user_login_%s_%s", "user_login", "value为UserVo类型", "k"),

    CHANNEL_DATA("channel_data_%s", "channel_data的key", "channel_data的value", "k"),

    PROGRAM("d_mai_program_%s", "节目id", "节目", "k"),

    PROGRAM_GROUP("d_mai_program_group_%s", "节目分组id", "节目分组", "k"),

    PROGRAM_SHOW_TIME("d_mai_program_show_time_%s", "节目演出时间id", "节目演出时间", "k"),

    PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH("d_mai_program_{%s}_seat_no_sold_resolution_hash_%s", "节目座位未售卖集合_节目id_节目类型id", "节目座位未售卖集合", "k"),

    PROGRAM_SEAT_LOCK_RESOLUTION_HASH("d_mai_program_{%s}_seat_lock_resolution_hash_%s", "节目座位锁定集合_节目id_节目类型id", "节目座位锁定集合", "k"),

    PROGRAM_SEAT_SOLD_RESOLUTION_HASH("d_mai_program_{%s}_seat_sold_resolution_hash_%s", "节目座位已售卖集合_节目id_节目类型id", "节目座位已售卖集合", "k"),

    PROGRAM_SEAT_ROW_INDEX("d_mai_program_{%s}_seat_row_index_%s", "节目排级未售座位索引_节目id_票档id", "节目排级未售座位索引", "k"),

    PROGRAM_SEAT_ROW_SEAT_IDS("d_mai_program_{%s}_seat_row_seat_ids_%s", "节目排级座位id索引_节目id_票档id", "field=排号 value=该排全部座位id(JSON数组)，供选座页按可视排拉取", "k"),

    PROGRAM_SEAT_VERSION("d_mai_program_{%s}_seat_version_%s", "节目座位图版本_节目id_票档id", "座位状态每变更一次自增，客户端据此做 If-None-Match 增量拉取", "k"),

    PROGRAM_SEAT_LOCK_OWNER("d_mai_program_{%s}_seat_lock_owner", "节目座位锁定归属_节目id", "座位id -> 订单号，释放锁座时校验归属", "k"),

    PROGRAM_SEAT_EMPTY_PLACEHOLDER("d_mai_program_{%s}_seat_empty_%s", "节目座位空结果占位_节目id_票档id", "DB 查空后的短 TTL 占位，防止重复打库", "k"),

    PROGRAM_SEAT_AVAIL_BITMAP("d_mai_program_{%s}_seat_avail_bm_%s", "节目可售座位位图_节目id_票档id", "bit=1 为可售 NO_SOLD", "k"),

    PROGRAM_SEAT_SOLD_BITMAP("d_mai_program_{%s}_seat_sold_bm_%s", "节目已售座位位图_节目id_票档id", "bit=1 为已售 SOLD", "k"),

    PROGRAM_SEAT_TOPOLOGY("d_mai_program_{%s}_seat_topo_%s", "节目座位静态拓扑_节目id_票档id", "紧凑段描述符 totalSeats|segStart:segLen,...", "k"),

    PROGRAM_SEAT_LOCK_OWNER_CATEGORY("d_mai_program_{%s}_seat_lock_owner_%s", "节目票档座位锁定归属_节目id_票档id", "denseIdx -> orderNumber", "k"),

    PROGRAM_SEAT_DENSE_INDEX("d_mai_program_{%s}_seat_dense_index_%s", "座位id到密集下标映射_节目id_票档id", "seatId -> denseIdx", "k"),

    WAITING_ROOM_SEQ("d_mai_wr_{%s}_seq", "虚拟排队室发号器_节目id", "全局 seq", "k"),
    WAITING_ROOM_USER_SEQ("d_mai_wr_{%s}_user_seq", "虚拟排队室用户序号_节目id", "userId -> seqNo", "k"),
    WAITING_ROOM_CURSOR("d_mai_wr_{%s}_cursor", "虚拟排队室放行水位线_节目id", "admittedSeq", "k"),
    WAITING_ROOM_USED_BM("d_mai_wr_{%s}_used_bm", "虚拟排队室通行证消费位图_节目id", "SETBIT seqNo 1", "k"),

    WAITLIST_ZSET("d_mai_program_{%s}_waitlist_zset_%s", "候补暗池队列_节目id_票档id", "score=createTimeMicros", "k"),

    DARKPOOL_DELAYED("d_mai_program_darkpool_delayed", "暗池未命中延迟回流队列", "member=programId:categoryId, score=dueMs", "k"),

    PROGRAM_SEAT_DARKPOOL_BITMAP("d_mai_program_{%s}_darkpool_bm_%s", "节目暗池座位位图_节目id_票档id", "bit=1 为暗池待撮合", "k"),

    ORDER_ACCEPTED_SEQ("ticketflow_metrics_order_accepted_seq", "订单已受理累计水位", "用于虚拟排队室 AIMD 在途量反馈", "k"),
    ORDER_PERSISTED_SEQ("ticketflow_metrics_order_persisted_seq", "订单已落库累计水位", "用于虚拟排队室 AIMD 在途量反馈", "k"),

    PROGRAM_TICKET_CATEGORY_LIST("d_mai_program_ticket_category_list_%s", "节目票档集合id", "节目票档集合", "k"),

    PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION("d_mai_program_{%s}_ticket_remain_number_hash_resolution_%s", "节目余票数量_节目id_节目票档id", "节目余票数量", "k"),

    PROGRAM_CATEGORY_HASH("d_mai_program_category_hash", "节目类型hash集合", "节目类型hash集合", "k"),

    PROGRAM_RECORD("d_mai_program_record_{%s}", "节目记录id", "节目记录数据", "k"),

    PROGRAM_RECORD_FINISH("d_mai_program_record_finish_%s", "节目记录id", "节目记录数据", "k"),

    COUNTER_COUNT("d_mai_counter_count", "计数器的值的key", "计数器的值", "k"),

    COUNTER_TIMESTAMP("d_mai_counter_timestamp", "计数器的时间戳的key", "计数器的时间戳", "k"),

    VERIFY_CAPTCHA_ID("d_mai_verify_captcha_id_%s", "校验验证码id的key", "校验验证码id", "k"),

    TICKET_USER_LIST("d_mai_ticket_user_list_%s", "购票人列表的key", "购票人列表", "k"),

    ACCOUNT_ORDER_COUNT("d_mai_account_order_count_%s_{%s}", "账户下订单数量的key", "账户下订单数量；{programId} 保证与下单 Lua 其它 key 同 slot", "k"),

    ORDER_MQ("d_mai_order_mq_%s", "使用mq创建的订单的订单编号", "使用mq创建的订单的订单编号", "k"),

    DISCARD_ORDER("d_mai_discard_order_%s", "使用mq创建方式被丢弃的订单", "使用mq创建方式被丢弃的订单", "k"),

    ORDER_CREATE_PENDING("d_mai_order_create_pending_%s", "请求侧发送超时待确认订单_节目id", "发送超时待确认订单", "k"),

    PROGRAM_RECONCILIATION_DIRTY("d_mai_reconciliation_dirty_program", "待对账节目集合", "写入 DISCARD/PENDING 后登记，对账清空后移除", "k"),

    LOGIN_USER_MOBILE_ERROR("d_mai_login_user_mobile_error_%s", "登录错误的用户手机号key", "登录错误的用户手机号次数", "k"),

    LOGIN_USER_EMAIL_ERROR("d_mai_login_user_email_error_%s", "登录错误的用户邮箱key", "登录错误的用户邮箱次数", "k"),

    AREA_PROVINCE_LIST("d_mai_area_province_list", "省地区集合", "省地区集合数据", "k"),

    AREA_HOT_LIST("d_mai_area_hot_list", "热门城市列表", "静态运营数据；缓存它是因为底层按 name 查会全表扫", "k"),

    PROGRAM_ORDER_LOCK_RECORD("d_mai_program_order_lock_record_%s_%s", "节目订单锁定DB记录_节目id_订单号", "标记该订单已完成DB锁座", "k"),

    IDEMPOTENT_KEY("d_mai_idempotent_%s_%s", "幂等执行键_场景_业务键", "同一业务键在 TTL 内只执行一次", "k"),

    ORDER_REQUEST_IDEMPOTENT("d_mai_order_request_{%s}_%s", "下单幂等键_用户id_客户端requestId", "value=订单号；PENDING 表示首个请求仍在处理", "k"),

    RECONCILIATION_CURSOR("d_mai_reconciliation_cursor_%s", "对账游标_节目id", "上一轮处理到的 d_order_program.id，避免毒数据把批次永久卡在头部", "k"),

    ORPHAN_RECLAIM_ATTEMPT("d_mai_orphan_reclaim_attempt_%s_%s", "孤儿锁座回收失败次数_节目id_订单号", "value=失败次数（list 长度）；连续失败超过上限转人工", "k"),

    REGISTER_MOBILE_COUNT("d_mai_register_mobile_count_%s", "注册频控_手机号", "value=单日注册尝试次数，跨副本共享；超过阈值拒绝注册", "k"),

    ES_INDEX_RETRY("d_mai_es_index_retry", "ES 索引待补偿节目集合", "写入失败时登记 programId，由定时任务重试写入", "k"),
    USER_BLOOM_READY("d_mai_user_bloom_ready", "用户布隆过滤器全量加载完成标记",
            "启动时读它判断是否需要全量重灌；只写在本轮加载完整结束之后，中途失败则不存在", "k"),

    PROGRAM_BLOOM_READY("d_mai_program_bloom_ready", "节目布隆过滤器全量加载完成标记",
            "启动时读它判断是否需要全量重灌；只写在本轮加载完整结束之后，中途失败则不存在", "k"),

    CAPTCHA_CHECK("RUNNING:CAPTCHA:%s", "验证码坐标校验", "滑块校验通过后写入的一次性坐标凭据", "k"),

    CAPTCHA_SECOND("RUNNING:CAPTCHA:second-%s", "验证码二次校验凭据", "value=captchaId|token，绑定业务主体且一次性消费", "k");

    private final String key;

    private final String keyIntroduce;

    private final String valueIntroduce;

    private final String author;

    RedisKeyManage(String key, String keyIntroduce, String valueIntroduce, String author) {
        this.key = key;
        this.keyIntroduce = keyIntroduce;
        this.valueIntroduce = valueIntroduce;
        this.author = author;
    }
}