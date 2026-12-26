package com.ticketflow.observability;

/**
 * 业务指标词典。
 *
 * <p>命名规范：{@code ticketflow_<模块>_<事件>[_<单位>]}，单位使用基础单位
 * （计数 {@code _total}、时长 {@code _seconds}），与 Prometheus 约定一致。
 *
 * <p>新增或改名指标时，需同步检查 {@code docker/prometheus/rules/ticketflow-alerts.yml}
 * 与 {@code docker/grafana/dashboards/ticketflow-overview.json}，避免规则与面板引用空指标。
 */
public final class Metrics {

    private Metrics() {
    }

    /* ==================== 订单创建（order-service） ==================== */

    /** 订单创建失败总数（消费超时丢弃 / 建单异常），tags：{@link #REASON}。
     *  （不携带 programId：无界标签会撑爆 Prometheus 时间线；按节目定位从 DISCARD_ORDER 记录取） */
    public static final String ORDER_CREATE_FAIL_TOTAL = "ticketflow_order_create_fail_total";

    /**
     * 丢弃消息持久化失败总数：Redis DISCARD_ORDER 与 Kafka DLQ 均不可用。
     * 这是需要立即人工介入的信号，不能被 offset 提交掩盖。
     */
    public static final String ORDER_DISCARD_PERSIST_FAIL_TOTAL =
            "ticketflow_order_discard_persist_fail_total";

    /**
     * 建单成功（真的落库了）的数量，tags：{@link #VERSION}。
     * <p>
     * 它是<b>端到端落库率的分子</b>：
     * {@code sum(rate(ticketflow_order_created_total[5m])) / sum(rate(ticketflow_program_stock_deduct_total{result="success"}[5m]))}。
     * 异步架构下“受理成功 ≠ 订单落库成功”，只看受理成功率会得到一个好看但不可信的数字。
     */
    public static final String ORDER_CREATED_TOTAL = "ticketflow_order_created_total";

    /**
     * 建单消息从下单到被消费处理所经过的时长（秒），tags：{@link #VERSION}。
     * <p>
     * 它比“积压条数”更贴近业务：消费者会因为“消息延迟超过 60 秒”主动丢弃（那时用户已经不等了），
     * 所以这个值的 p99 直接反映“离丢弃还有多远”。
     */
    public static final String ORDER_CREATE_DELAY_SECONDS = "ticketflow_order_create_delay_seconds";
    /** 失败原因 tag key */
    public static final String REASON = "reason";
    /** 消费延迟超过阈值被丢弃（V2） */
    public static final String REASON_CREATE_ORDER_DELAY = "CREATE_ORDER_DELAY";
    /** 消费建单异常 */
    public static final String REASON_CREATE_ORDER_FAIL = "CREATE_ORDER_FAIL";

    /* ==================== 库存扣减（program-service，Lua 原子扣减） ==================== */

    /** Lua 扣减调用结果分桶总数，tags：{@link #VERSION} / {@link #RESULT} */
    public static final String STOCK_DEDUCT_TOTAL = "ticketflow_program_stock_deduct_total";
    /** Lua 扣减耗时分布（Timer，单位秒），tags：{@link #VERSION} / {@link #RESULT} */
    public static final String STOCK_DEDUCT_DURATION_SECONDS = "ticketflow_program_stock_deduct_duration_seconds";
    /** 下单版本 tag key（V2） */
    public static final String VERSION = "version";
    public static final String VERSION_V2 = "V2";
    /** 结果 tag key */
    public static final String RESULT = "result";
    /** 扣减成功（Lua code=0） */
    public static final String RESULT_SUCCESS = "success";
    /** 业务拒绝：座位/余票/价格校验失败（节目域 30 段的参数/不存在/冲突类码） */
    public static final String RESULT_FAIL = "fail";

    /** 脚本执行异常 */
    public static final String RESULT_ERROR = "error";
    /** 返回体缺失/未知错误码 */
    public static final String RESULT_UNKNOWN = "unknown";
    /** 延迟取消订单已关单 */
    public static final String RESULT_CANCELLED = "cancelled";
    /** 订单已处于终态，本次消费幂等跳过 */
    public static final String RESULT_NOOP = "noop";

    /* ==================== 延迟订单取消（program/order 经 Redisson 延迟队列） ==================== */

    /** 延迟取消消息投递结果总数，tags：{@link #RESULT}（success/fail） */
    public static final String DELAY_ORDER_CANCEL_SEND_TOTAL = "ticketflow_delay_cancel_send_total";
    /** 延迟取消消息消费结果总数，tags：{@link #RESULT}（cancelled/noop/error） */
    public static final String DELAY_ORDER_CANCEL_CONSUME_TOTAL = "ticketflow_delay_cancel_consume_total";

    /* ==================== 对账任务（order-service，每分钟） ==================== */

    /** 对账任务执行结果总数，tags：{@link #RESULT}（success/empty/error/skipped） */
    public static final String RECONCILIATION_TASK_TOTAL = "ticketflow_reconciliation_task_total";
    /** 对账任务单轮补偿节目数（每个 programId 一次补偿流程计 1） */
    public static final String RECONCILIATION_COMPENSATE_TOTAL = "ticketflow_reconciliation_compensate_total";
    /**
     * 对账流水非法键跳过次数。
     * <p>
     * 键格式为 {@code 记录类型_记录标识_用户id}，历史数据里存在 {@code reduce_null_1} 这类缺少记录标识的行：
     * 直接 Long.valueOf 会抛异常打挂整轮对账，所以必须跳过并计数。这个指标必须配告警——
     * 跳过意味着对应订单不会被自动标记对账，静默积压等于永久不一致。
     */
    public static final String RECONCILE_INVALID_KEY_TOTAL = "ticketflow_reconcile_invalid_key_total";

    /**
     * ES 索引初始化结果，tags：{@link #RESULT}（success/error/skipped）。
     * <p>
     * 缺这个指标时，"索引没建好"只表现为搜索页数据陈旧，
     * 而日志里是一行被轮转掉的 error。
     */
    public static final String ES_INDEX_INIT_TOTAL = "ticketflow_es_index_init_total";

    /** 单文档索引写入结果，tags：{@link #RESULT}（success/error）。 */
    public static final String ES_INDEX_WRITE_TOTAL = "ticketflow_es_index_write_total";

    /**
     * ES 索引失败补偿任务的结果，tags：{@link #RESULT}。
     * <p>
     * 写入失败的节目会进入 {@code ES_INDEX_RETRY}，本指标回答「补偿有没有真的在跑」。
     * {@code error} 连续非零说明索引仍追不上，需要告警。
     */
    public static final String ES_INDEX_RETRY_TOTAL = "ticketflow_es_index_retry_total";

    /* ==================== 定时任务轮次（统一口径） ==================== */

    /**
     * 每个定时任务的轮次结果，tags：{@code task=<任务名>} + {@link #RESULT}（success/skipped/error）。
     * <p>
     * 由 {@code ScheduledRoundRunner} 统一产出。任务体自己的 metric 通常是"逐单/逐条"语义，
     * 不能用来回答"任务还在不在跑"——缺了这个指标，只能写 absent_over_time(total)，
     * 既分不清"没调度"和"调度了但没产出"，也分不清"跑成功"和"被跳过"。
     */
    public static final String SCHEDULED_ROUND_TOTAL = "ticketflow_scheduled_round_total";

    /* ==================== 数据治理 ==================== */

    /** 数据治理任务处理行数/批次，tags：{@link #RESULT}（success/dry_run/skipped/error/logical_only） */
    public static final String DATA_RETENTION_TOTAL = "ticketflow_data_retention_total";
    /** dry-run 只统计不执行 */
    public static final String RESULT_DRY_RUN = "dry_run";
    /**
     * 下单失败后的 Redis 座位/余票回滚结果，tags：{@link #RESULT}。
     * <p>
     * 取值：{@link #RESULT_SUCCESS}（回滚了座位）、{@link #RESULT_SKIPPED}（座位已不属于本单，
     * 一个都没回滚）、{@link #RESULT_ERROR}（回滚失败并已写 DISCARD_ORDER 等待对账）。
     * 缺这个指标时，"Lua 扣了但回滚没生效"在生产上完全静默。
     */
    public static final String ROLLBACK_TOTAL = "ticketflow_order_rollback_total";

    /**
     * 治理动作实际只做了逻辑删除（status=0，行仍在表里、磁盘不释放）。
     * <p>
     * 全局开了 logic-delete-field 之后，deleteBatchIds 全部翻译成 UPDATE。
     * 这个桶存在的意义是让"清理任务跑了但表还在长"变成可见事实，而不是靠人猜。
     */
    public static final String RESULT_LOGICAL_ONLY = "logical_only";

    /**
     * 补偿队列里最老一条的年龄（秒），tags：{@code kind}（discard / pending）。
     * <p>
     * 只有"有多少条"看不出"最老那条多久了"。50 条积压 1 分钟与 1 条积压 3 天，
     * 后者才是要叫人的——前者的量反而更大。这条 gauge 让"正在烂掉"变得可见。
     */
    public static final String COMPENSATE_BACKLOG_AGE_SECONDS = "ticketflow_compensate_backlog_age_seconds";
    /** 积压种类标签名 */
    public static final String KIND = "kind";
    /** 被丢弃的订单（DISCARD_ORDER） */
    public static final String KIND_DISCARD = "discard";
    /** Kafka 超时降级、待确认的订单（ORDER_CREATE_PENDING） */
    public static final String KIND_PENDING = "pending";

    /**
     * 节目缓存失效广播（Redis Stream）的推送结果，tags：{@link #RESULT}（success / error）。
     * <p>
     * push 失败时本机缓存已经失效、Redis key 也已经删了，只差"其它实例的本地缓存"没收到通知
     * （靠 TTL 兜底）。这条计数让这种"部分成功"可见，而不是整条链路报一个笼统的失败。
     */
    public static final String CACHE_INVALIDATION_TOTAL = "ticketflow_cache_invalidation_total";

    /**
     * 提交后动作的派发结果，tags：{@link #RESULT}（dispatched / rejected / sync_fallback）。
     * <p>
     * 池满时"有兜底"的工作会被丢弃——这条计数是唯一能看见它的地方。
     * 没有它，"异步化把活悄悄丢了"完全静默，而定时任务要等一整轮才发现。
     */
    public static final String POST_COMMIT_DISPATCH_TOTAL = "ticketflow_post_commit_dispatch_total";

    /* ==================== 业务 SLO ==================== */

    /** 下单受理量（program-service 扣减成功、进入建单流程），用于与落库量对比得到落库率 */
    public static final String ORDER_ACCEPT_TOTAL = "ticketflow_order_accept_total";
    /** 支付成功量（订单服务确认渠道已支付），与受理量对比得到支付转化率 */
    public static final String PAY_SUCCESS_TOTAL = "ticketflow_pay_success_total";
    /** 对账单轮耗时（秒），用于观察对账收敛 P99 */
    public static final String RECONCILE_DURATION_SECONDS = "ticketflow_reconcile_duration_seconds";

    /* ==================== 退票闭环 ==================== */

    /** 退票申请/审核/执行结果，tags：{@link #RESULT} */
    public static final String ORDER_REFUND_APPLY_TOTAL = "ticketflow_order_refund_apply_total";
    /** 审核通过 */
    public static final String RESULT_APPROVED = "approved";
    /** 提交后动作正常入池 */
    public static final String RESULT_DISPATCHED = "dispatched";
    /** 提交后动作退回调用线程同步执行（guaranteed 语义） */
    public static final String RESULT_SYNC_FALLBACK = "sync_fallback";

    /** 审核拒绝 */
    public static final String RESULT_REJECTED = "rejected";

    /* ==================== 出票核销 ==================== */

    /** 出票/核销结果，tags：{@link #RESULT} */
    public static final String TICKET_OPERATE_TOTAL = "ticketflow_ticket_operate_total";

    /* ==================== 支付对账（order-service，每 2 分钟） ==================== */

    /**
     * 支付对账结果总数，tags：{@link #RESULT}。
     * 取值：no_channel / not_paid / refunded / refund_failed / check_failed / skipped / error。
     * <p>
     * 其中 <b>refunded 是资损信号</b>：出现它说明“渠道收了钱、回调却丢了、订单已被取消”，
     * 靠主动查渠道才发现并退的款。
     */
    public static final String PAYMENT_RECONCILE_TOTAL = "ticketflow_payment_reconcile_total";
    /** 对账无数据（健康空跑） */
    public static final String RESULT_EMPTY = "empty";
    /**
     * 本轮被跳过：上一轮还在跑（单线程 + 不排队），或提交被拒绝。
     * 跳过本身不丢数据（下轮扫的是同一个时间窗口），连续多轮跳过才说明单轮对账变慢了，需要告警。
     */
    public static final String RESULT_SKIPPED = "skipped";

    /* ==================== 节目数据同步（order-service，事务外 outbox，每分钟） ==================== */

    /**
     * 支付/取消后"把节目服务 DB 收敛到目标状态"的结果总数，tags：{@link #RESULT}。
     * 取值：
     * <ul>
     *   <li>{@link #RESULT_SUCCESS}：首次推送就成功；</li>
     *   <li>{@link #RESULT_VERIFIED}：推送返回失败/超时，但复核发现 DB 其实已生效（响应丢失），不重复推送；</li>
     *   <li>{@link #RESULT_RETRY}：本次没收敛，已排下一轮重试；</li>
     *   <li>{@link #RESULT_NOT_CONVERGED}：Redis（权威）还没收敛，拒绝推进 DB，退避重试；</li>
     *   <li>{@link #RESULT_DEAD}：重试次数用尽，转人工——<b>这是要叫人的信号</b>；</li>
     *   <li>{@link #RESULT_OCCUPIED}：座位已被另一个订单占用（抢票场景的正常结果），无需同步、直接收尾；</li>
     *   <li>{@link #RESULT_UNSYNCED}：差异扫描发现"终态订单却没有同步登记"，同样需要人工确认；</li>
     *   <li>{@link #RESULT_ERROR}：同步过程抛异常。</li>
     * </ul>
     */
    public static final String ORDER_PROGRAM_SYNC_TOTAL = "ticketflow_order_program_sync_total";
    /** 推送返回失败但复核发现已生效（响应丢失，不重复推送） */
    public static final String RESULT_VERIFIED = "verified";
    /** 未收敛，已排下一轮重试 */
    public static final String RESULT_RETRY = "retry";
    /** Redis 权威数据还没收敛，拒绝把 DB 推到前面 */
    public static final String RESULT_NOT_CONVERGED = "not_converged";
    /** 重试次数用尽，转人工 */
    public static final String RESULT_DEAD = "dead";
    /** 差异扫描发现终态订单未登记节目数据同步 */
    public static final String RESULT_UNSYNCED = "unsynced";
    /** 座位已被其它订单占用：反向同步不可能成功，也无需同步 */
    public static final String RESULT_OCCUPIED = "occupied";

    /* ==================== 退款收尾（order-service，渠道退款成功后） ==================== */

    /**
     * 「渠道已付款、本地订单已取消」的退款在本地收尾的结果总数，tags：{@link #RESULT}。
     * 取值：
     * <ul>
     *   <li>{@link #RESULT_SUCCESS}：主表置已退单（带退款时间）+ 购票人子表 + 对账标记一次事务写完；</li>
     *   <li>{@link #RESULT_IDEMPOTENT}：重复回调/对账重试，本地已是已退单；</li>
     *   <li>{@link #RESULT_ERROR}：<b>钱已退、本地状态没推进</b>，要叫人——限购额度不会释放、资金侧无退款流水。</li>
     * </ul>
     */
    public static final String ORDER_REFUND_SETTLE_TOTAL = "ticketflow_order_refund_settle_total";
    /** 重复调用命中幂等（本地已是终态） */
    public static final String RESULT_IDEMPOTENT = "idempotent";
    /**
     * 退款已受理但<b>渠道还没确认到账</b>（退款单状态 4/1/3），订单保持已取消等待对账重试。
     * 这一类不能再靠「退款请求返回成功」推断成已退单——钱可能没到买家手上。
     */
    public static final String RESULT_UNCONFIRMED = "unconfirmed";
    /**
     * 退款单长期停在"受理待确认/处理中"，渠道始终不给结论：钱可能已经退出去了。
     * <p>
     * 这是必须人工核对的信号，不能只在日志里出现一行 error。
     */
    public static final String RESULT_STALE = "stale";

    /**
     * 「支付后主动核对」（{@code OrderService#payCheck}）把渠道确认的状态落到本地订单的结果总数，
     * tags：{@link #RESULT}。
     * <p>
     * 取值：
     * <ul>
     *   <li>{@link #RESULT_SUCCESS}：状态已落库，返回视图与数据库一致；</li>
     *   <li>{@link #RESULT_CONCURRENT}：状态已被另一条流程改掉（回调/另一实例/关单任务），
     *       按数据库最新状态回显——这是正常的并发仲裁；</li>
     *   <li>{@link #RESULT_FAIL}：<b>渠道说收款了、本地却写失败</b>，要叫人：
     *       接口这次如实报错，订单会被关单任务取消并退款，但这类量说明写链路有故障。</li>
     * </ul>
     */
    public static final String ORDER_PAY_CHECK_TOTAL = "ticketflow_order_pay_check_total";

    /* ==================== 退款受理与确认（pay-service） ==================== */

    /**
     * 退款受理结果总数（{@code PayService#refund}），tags：{@link #RESULT}。
     * 取值：
     * <ul>
     *   <li>{@link #RESULT_ACCEPTED}：本次首次受理，已落「受理待确认」退款单后调渠道；</li>
     *   <li>{@link #RESULT_SUCCESS}：渠道同步确认已退款（refund_status=2）；</li>
     *   <li>{@link #RESULT_PROCESSING}：渠道受理，退款处理中（refund_status=1），由确认任务跟进；</li>
     *   <li>{@link #RESULT_UNKNOWN}：<b>钱可能已经退出去了但结果未知</b>（refund_status=4），必须靠确认任务查渠道；</li>
     *   <li>{@link #RESULT_FAIL}：渠道明确失败/关闭（refund_status=3），可用同一幂等键重入；</li>
     *   <li>{@link #RESULT_IDEMPOTENT}：同一幂等键重试命中已有退款单。</li>
     * </ul>
     */
    public static final String PAY_REFUND_TOTAL = "ticketflow_pay_refund_total";
    /** 首次受理（已落受理单） */
    public static final String RESULT_ACCEPTED = "accepted";
    /** 渠道受理中（refund_status=1） */
    public static final String RESULT_PROCESSING = "processing";

    /**
     * 退款确认任务单条结果总数（{@code RefundCheckTask}），tags：{@link #RESULT}。
     * 取值：{@link #RESULT_SUCCESS} / {@link #RESULT_PROCESSING} / {@link #RESULT_FAIL} / {@link #RESULT_ERROR} / {@link #RESULT_UNKNOWN}。
     * <p>
     * 其中 {@code fail}/{@code unknown} 是<b>要叫人的信号</b>：钱退没退成必须有人工出口，
     * 不能只留一行日志。
     */
    public static final String PAY_REFUND_CHECK_TOTAL = "ticketflow_pay_refund_check_total";

    /* ==================== 未支付账单主动查单（pay-service，每 2 分钟） ==================== */

    /**
     * 「账单还是未支付」时主动问渠道的结果总数（{@code PayBillReconcileTask}），tags：{@link #RESULT}。
     * <p>
     * 背景：支付成功的实时链路只有「渠道回调」一条。回调丢了以后，账单会永远停在未支付，
     * 用户却已经付钱——只能靠主动查单发现并补状态。
     * 取值：
     * <ul>
     *   <li>{@link #RESULT_PAID}：渠道确认已支付、账单已补成已支付，<b>这个数字就是「回调丢了」的量</b>；</li>
     *   <li>{@link #RESULT_CLOSED}：渠道侧交易已关闭（超时未支付），本地账单同步置已取消；</li>
     *   <li>{@link #RESULT_UNPAID}：渠道侧仍是待支付，正常；</li>
     *   <li>{@link #RESULT_QUERY_FAILED}：查渠道失败/查不到单，下轮再查；</li>
     *   <li>{@link #RESULT_AMOUNT_MISMATCH}：渠道已支付但金额与账单不一致，<b>要叫人</b>
     *       （不能改状态：金额是后续退款与对账的依据）；</li>
     *   <li>{@link #RESULT_CONCURRENT}：条件更新 0 行，已被回调或其它实例先改掉；</li>
     *   <li>{@link #RESULT_SKIPPED} / {@link #RESULT_ERROR}。</li>
     * </ul>
     */
    public static final String PAY_BILL_RECONCILE_TOTAL = "ticketflow_pay_bill_reconcile_total";
    /** 渠道确认已支付、本地账单补正为已支付（回调丢失的证据） */
    public static final String RESULT_PAID = "paid";
    /** 渠道侧交易已关闭，账单同步置已取消 */
    public static final String RESULT_CLOSED = "closed";
    /** 渠道侧仍是待支付（正常情况下就是这个） */
    public static final String RESULT_UNPAID = "unpaid";
    /** 查渠道失败/查不到单 */
    public static final String RESULT_QUERY_FAILED = "query_failed";
    /** 渠道已支付但金额与本地账单不一致（不能自动改状态） */
    public static final String RESULT_AMOUNT_MISMATCH = "amount_mismatch";
    /** 条件更新 0 行，已被回调/其它实例抢先 */
    public static final String RESULT_CONCURRENT = "concurrent";
    /* ==================== 延迟队列死信（order-service / program-service） ==================== */

    /**
     * 延迟队列消息转入死信的条数，tags：{@link #TAG_TOPIC}（含分区后缀的 topic）。
     * <p>
     * 只在写死信时打一行日志是不够的：没有指标、没有读取接口、也没有 TTL 时，
     * 死信既不会被监控发现，也没有人能重放。这个指标出现非零值就意味着
     * 「有消息重试到上限仍未被消费」，必须人工核对或重放。
     */
    public static final String DELAY_QUEUE_DEAD_LETTER_TOTAL = "ticketflow_delay_queue_dead_letter_total";
    /** 指标标签名：延迟队列主题（含分区后缀） */
    public static final String TAG_TOPIC = "topic";

    /* ==================== 消息对账重投（customize-service，每分钟） ==================== */

    /**
     * 可靠消息对账「重投同一条消息」的结果总数，tags：{@link #RESULT}。
     * <p>
     * 每次重投不能把对账状态重置回「未对账」，也不能既不记次数也不写终态，
     * 否则同一条失败消息每分钟被无限重投，永远没有人工出口。每次重投都记录次数与下次时间（指数退避），
     * 超过上限转 {@code RECONCILIATION_FAIL} 并记为 {@link #RESULT_DEAD} 的指标——这个数字非零就是要人工介入。
     * 取值：{@link #RESULT_SUCCESS}（重投成功）/ {@link #RESULT_RETRY}（本次失败已排下次）/
     * {@link #RESULT_DEAD}（重投次数用尽，转人工）。
     */
    public static final String MESSAGE_RECONCILE_TOTAL = "ticketflow_message_reconcile_total";

    /* ==================== 超时未支付订单兜底关单（order-service，每 5 分钟） ==================== */

    /**
     * 超时未支付订单兜底关单任务的轮次结果总数（{@code UnpaidOrderCancelTask}），tags：{@link #RESULT}。
     * <p>
     * 它是延迟队列之外的第二轨：延迟队列消息丢了、消费异常了，未支付订单会永远停在 NO_PAY，
     * 座位与余票被僵尸占用且没有任何东西会去释放。这个任务的 {@code success} 非零
     * 就说明第一轨（延迟队列）漏了单，属于需要追查的信号。
     * 取值：{@link #RESULT_SUCCESS} / {@link #RESULT_EMPTY} / {@link #RESULT_SKIPPED} / {@link #RESULT_ERROR}
     * / {@link #RESULT_PAID_CONVERGED} / {@link #RESULT_PAID_CONVERGE_FAILED}。
     */
    public static final String UNPAID_ORDER_CANCEL_TOTAL = "ticketflow_unpaid_order_cancel_total";
    /** 渠道已收款且订单已补正为已支付/已进入退款 */
    public static final String RESULT_PAID_CONVERGED = "paid_converged";
    /** 渠道已收款但订单补正失败；下轮继续重试并触发告警 */
    public static final String RESULT_PAID_CONVERGE_FAILED = "paid_converge_failed";

    /* ==================== 消息记录对账（customize-service，每分钟） ==================== */

    /**
     * 消息记录对账任务的轮次结果总数（{@code MessageRecordTask}），tags：{@link #RESULT}。
     * <p>
     * 注意与 {@link #MESSAGE_RECONCILE_TOTAL} 区分：那个统计的是「单条消息重投」的结果，
     * 这个统计的是「整轮对账任务」跑没跑、跳没跳、炸没炸。两者缺一不可——
     * 只有单条重投指标时，任务整体停摆（锁抢不到、线程池拒绝、实例没起来）是完全静默的。
     */
    public static final String MESSAGE_RECORD_TASK_TOTAL = "ticketflow_message_record_task_total";

    /* ==================== 孤儿锁座回收（program-service，每 5 分钟） ==================== */

    /**
     * 孤儿锁座回收的裁决结果总数，tags：{@link #RESULT}。
     * <p>
     * 取值：
     * <ul>
     *   <li>{@link #RESULT_SUCCESS}：本轮扫描完成 / 单条回收成功；</li>
     *   <li>{@link #RESULT_DRY_RUN}：dry-run 只统计不动作（<b>这个数字就是「一天有多少孤儿」</b>）；</li>
     *   <li>{@link #RESULT_SKIPPED}：查到订单，不是孤儿；</li>
     *   <li>{@link #RESULT_EMPTY}：本轮没有节目可扫；</li>
     *   <li>{@link #RESULT_ERROR}：扫描或回收失败；</li>
     *   <li>{@link #RESULT_DEAD}：单条连续失败超过上限，转人工——<b>要叫人的信号</b>。</li>
     * </ul>
     */
    public static final String ORPHAN_RECLAIM_TOTAL = "ticketflow_orphan_reclaim_total";

    /**
     * 孤儿锁座扫描的<b>轮次</b>结果总数，tags：{@link #RESULT}（success/empty/skipped/error）。
     * <p>
     * 必须与 {@link #ORPHAN_RECLAIM_TOTAL} 分开：那个统计"单条候选被怎么裁决"，
     * 这个统计"这一轮跑没跑、扫没扫到节目"。混在一个 counter 里会让
     * {@code result=success} 同时表示"回收成功"和"本轮跑完"，数字无法解读。
     */
    public static final String ORPHAN_SCAN_ROUND_TOTAL = "ticketflow_orphan_scan_round_total";

    /**
     * 被判定为孤儿的锁座「年龄」（秒，Timer）。
     * <p>
     * 观察分布的核心产出：如果这个分布整体很大（比如集中在数小时），说明回收阈值
     * 可以放宽、扫描频率可以降低；如果集中在 10~20 分钟，说明事故发生在「Lua 成功到发消息」
     * 那一小段，扫描频率需要保持。
     */
    public static final String ORPHAN_LOCK_AGE_SECONDS = "ticketflow_orphan_lock_age_seconds";

    /* ==================== 锁持有时间（容量决策依据） ==================== */

    /**
     * 分布式锁持有时间（Timer，单位秒），tags：{@link #SCENE}。
     * <p>
     * 为什么必须单独量它：锁内的远程调用（渠道查询、Feign 回写）不会报错、不会超时失败，
     * 只会让持锁时间从毫秒级涨到秒级，表现为「并发一高就大面积 tryLock 超时」——
     * 而超时指标只告诉你「锁抢不到」，不告诉你「锁被谁占了多久」。
     * 没有这个分布，锁内远程调用外移的收益无法证明，也无法判断持锁时间是否真的降下来了。
     * <p>
     * {@code scene} 取锁名的方法段（如 {@code payCheck} / {@code alipayNotify} / {@code confirm}），
     * 是有限枚举，不会造成时间线爆炸。
     */
    public static final String LOCK_HOLD_SECONDS = "ticketflow_lock_hold_seconds";
    /** 指标标签名：锁场景（取锁名的方法段） */
    public static final String SCENE = "scene";

    /* ==================== 订单列表分页深度（keyset 分页触发条件） ==================== */

    /**
     * 订单列表查询的页码分桶计数，tags：{@link #PAGE_BUCKET}。
     * <p>
     * {@code selectList} 用 {@code limit offset, size} 深分页：分片广播下 offset 越大，
     * 每张物理表都要先丢弃前 N 行。是否值得改成 keyset 分页，取决于「用户实际翻到多深」——
     * 这个指标就是那个依据。分桶而不是精确页码：精确页码是无界标签。
     * <p>
     * 取值见 {@link #PAGE_BUCKET_1} … {@link #PAGE_BUCKET_DEEP}。
     */
    public static final String ORDER_LIST_PAGE_BUCKET = "ticketflow_order_list_page_bucket";
    /** 指标标签名：页码分桶 */
    public static final String PAGE_BUCKET = "bucket";
    /** 第 1 页（绝大多数请求） */
    public static final String PAGE_BUCKET_1 = "1";
    /** 第 2~3 页 */
    public static final String PAGE_BUCKET_2_3 = "2-3";
    /** 第 4~5 页 */
    public static final String PAGE_BUCKET_4_5 = "4-5";
    /** 第 6~10 页 */
    public static final String PAGE_BUCKET_6_10 = "6-10";
    /** 第 10 页以上：深分页，keyset 分页的真正目标 */
    public static final String PAGE_BUCKET_DEEP = "10+";

    /* ==================== 节目维度 QPS（单 slot 容量决策依据） ==================== */

    /**
     * 按节目统计的下单请求量（Counter），tags：{@link #PROGRAM}。
     * <p>
     * <b>基数保护</b>：programId 本身是无界标签，直接打上去会让 Prometheus 时间线爆炸
     * （这也是其它指标刻意不带 programId 的原因）。这里用
     * {@code ProgramQpsMeter} 做进程内 top-N 聚合：只把当前窗口内请求量最高的 N 个节目
     * 暴露成标签，其余全部归入 {@code other}。这样标签基数被硬性封在 N+1 个，
     * 又能回答「是不是某一个节目把单个分片打满了」这个问题。
     * <p>
     * 它对应的决策：单 slot 分桶 / 本地库存段拆分是否值得做。
     */
    public static final String PROGRAM_SLOT_QPS = "ticketflow_program_slot_qps";
    /** 指标标签名：节目 id（top-N，其余为 other） */
    public static final String PROGRAM = "program";
    /** 未进入 top-N 的节目统一归到这个标签值 */
    public static final String PROGRAM_OTHER = "other";

    /* ==================== 候补 / 暗池 / 虚拟排队室 ==================== */

    /** 候补单生命周期计数（Counter），tags：{@link #RESULT} */
    public static final String WAITLIST_TOTAL = "ticketflow_waitlist_total";
    /** 暗池撮合/回流/回滚计数（Counter），tags：{@link #RESULT} */
    public static final String DARKPOOL_TOTAL = "ticketflow_darkpool_total";
    /** 虚拟排队室取号/轮询/直通/拒绝计数（Counter），tags：{@link #RESULT} */
    public static final String WAITING_ROOM_TOTAL = "ticketflow_waiting_room_total";

    public static final String RESULT_CREATED = "created";
    public static final String RESULT_FULFILLED = "fulfilled";
    public static final String RESULT_UNFULFILLED = "unfulfilled";
    public static final String RESULT_MATCHED = "matched";
    public static final String RESULT_FLUSHED = "flushed";
    public static final String RESULT_FLUSH_FAILED = "flush_failed";
    public static final String RESULT_ROLLBACK = "rollback";
    public static final String RESULT_ENTER = "enter";
    public static final String RESULT_POLL = "poll";
    public static final String RESULT_DIRECT_PASS = "direct_pass";
    public static final String RESULT_CONSUME_REJECTED = "consume_rejected";
    public static final String RESULT_PASS_REJECTED = "pass_rejected";
}
