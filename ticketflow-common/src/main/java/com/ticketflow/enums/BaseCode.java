package com.ticketflow.enums;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 全局错误码（{@code MMCCNN} 六位结构码）。
 * <p>
 * <b>为什么是结构化的</b>：流水号编号只反映"什么时候加进来"，不反映"是什么"，
 * 前端、调用方与 Lua 只能靠手写清单维护哪些码属于哪个服务、客户端该怎么办。
 * 结构化后"哪个服务""客户端该怎么办"都能从码里算出来。
 *
 * <pre>
 * MM  CC  NN
 * │   │   └── 序号 01-99（同模块同类别内自增，不跳号、不复用）
 * │   └────── 类别 01-09（决定客户端行为，见 {@link Category}）
 * └────────── 模块 10-90（决定找哪个服务，见 {@link Module}）
 * </pre>
 *
 * 例：{@code 300301} = 节目域(30) · 状态冲突(03) · 座位已锁定(01)。
 * <p>
 * 取值约定：
 * <ul>
 *   <li>成功固定 {@code 0}（前端/客户端/网关全链路依赖，不可更名改值）；</li>
 *   <li><b>不出现负数码</b>：{@code -1}/{@code -100} 在 JSON、跨语言、无符号整型场景都是坑，
 *       系统级兜底统一为 {@link #SYSTEM_ERROR}；</li>
 *   <li>不设占位空号：新增码在所属模块·类别内顺序追加，序号连续。</li>
 * </ul>
 * 结构性约束由 {@code BaseCodeContractTest} 机检：码唯一、reason 唯一、模块/类别与码值一致、
 * Lua 里的码必须是本枚举的子集、全仓不得存在无 code 的业务异常。
 */
public enum BaseCode {

    /* ==================== 0 成功 ==================== */

    SUCCESS(0, "OK", "ok", Module.NONE, Category.SUCCESS),

    /* ==================== 10 网关 ==================== */

    /** 管理端令牌缺失或不匹配（AdminAccessFilter）。 */
    ADMIN_TOKEN_INVALID(100401, "管理端令牌无效", "gateway.admin.token.invalid", Module.GATEWAY, Category.AUTH),
    /** 网关查不到登录态（TokenService）：会话缺失/已登出/签名不匹配。 */
    LOGIN_USER_NOT_EXIST(100402, "用户没有登录", "gateway.session.absent", Module.GATEWAY, Category.AUTH),
    /** 网关限流（单机信号量或 Redis 令牌桶）。 */
    OPERATION_IS_TOO_FREQUENT_PLEASE_TRY_AGAIN_LATER(100501, "操作太频繁，请稍后再试",
            "gateway.rate.limited", Module.GATEWAY, Category.CONCURRENCY),
    /** 路由不存在。消息含占位符，由网关 String.format 填充（唯一允许带模板的业务码）。 */
    NOT_FOUND(100801, "not found api %s %s", "gateway.route.not_found", Module.GATEWAY, Category.ROUTE),
    /** 内部接口禁止外部直接访问（InternalAccessFilter 直接 404，与路由不存在同形）。 */
    INTERNAL_ENDPOINT_FORBIDDEN(100802, "内部接口禁止外部直接访问", "gateway.route.internal",
            Module.GATEWAY, Category.ROUTE),

    /* ==================== 11 框架 / 中间件 ==================== */

    REDIS_STREAM_CONSUMER_TYPE_NOT_EXIST(110101, "redisStream消费方式不存在",
            "framework.redis.stream.consumer_type", Module.FRAMEWORK, Category.PARAM),
    COMPOSITE_NOT_EXIST(110301, "通用验证不存在", "framework.composite.not_found",
            Module.FRAMEWORK, Category.CONFLICT),
    /**
     * 分布式锁加锁失败。
     * <p>
     * 归 CONCURRENCY（可重试）：抢锁失败会在几百毫秒内自愈，按不可重试处理等于把可恢复故障变成用户丢单。
     */
    SERVICE_LOCK_FAIL(110501, "分布式锁加锁失败", "framework.lock.acquire_failed",
            Module.FRAMEWORK, Category.CONCURRENCY),
    /** 记录流水写入重试次数用尽。 */
    MAX_RETRY_COUNT(110502, "添加记录流水失败超过最大重试次数", "framework.retry.exhausted",
            Module.FRAMEWORK, Category.CONCURRENCY),

    /* ==================== 12 通用 / 身份 ==================== */

    ARGUMENT_EMPTY(120101, "基础参数为空", "common.argument.empty", Module.COMMON, Category.PARAM),
    HEAD_ARGUMENT_EMPTY(120102, "请求头基础参数为空", "common.argument.header_empty",
            Module.COMMON, Category.PARAM),
    PARAMETER_ERROR(120103, "参数验证异常", "common.argument.invalid", Module.COMMON, Category.PARAM),
    CHANNEL_DATA_NOT_EXIST(120201, "没有找到ChannelData", "common.channel.not_found",
            Module.COMMON, Category.NOT_FOUND),
    RPC_RESULT_DATA_EMPTY(120202, "rpc服务返回数据为空", "common.rpc.empty_data",
            Module.COMMON, Category.NOT_FOUND),
    USER_AUTHENTICATION(120301, "用户已认证", "common.identity.already_authenticated",
            Module.COMMON, Category.CONFLICT),
    TOKEN_EXPIRE(120401, "token过期", "common.identity.token_expired", Module.COMMON, Category.AUTH),
    USER_NOT_LOGIN(120402, "用户未登录", "common.identity.required", Module.COMMON, Category.AUTH),
    EXECUTE_TIME_OUT(120601, "执行超时", "common.dependency.timeout", Module.COMMON, Category.DEPENDENCY),
    THREAD_INTERRUPTED(120901, "线程中断错误", "common.internal.thread_interrupted",
            Module.COMMON, Category.INTERNAL),

    /* ==================== 20 用户 ==================== */

    VERIFY_CAPTCHA_EMPTY(200101, "二次校验验证码的参数为空", "user.captcha.verification_missing",
            Module.USER, Category.PARAM),
    TWO_PASSWORDS_DIFFERENT(200102, "两次输入的密码不同", "user.password.mismatch",
            Module.USER, Category.PARAM),
    USER_MOBILE_AND_EMAIL_NOT_EXIST(200103, "用户手机和邮箱需要选择一个",
            "user.contact.missing", Module.USER, Category.PARAM),
    USER_MOBILE_EMPTY(200201, "用户手机号不存在", "user.mobile.not_found", Module.USER, Category.NOT_FOUND),
    USER_EMPTY(200202, "用户不存在", "user.account.not_found", Module.USER, Category.NOT_FOUND),
    USER_EMAIL_NOT_EXIST(200203, "用户邮箱不存在", "user.email.not_found", Module.USER, Category.NOT_FOUND),
    USER_EXIST(200301, "用户已存在", "user.account.duplicate", Module.USER, Category.CONFLICT),
    /**
     * 手机号已被注册（唯一键的最终判定）。
     * <p>
     * 与 {@link #USER_EXIST} 分开：前端要据此提示"这个手机号已注册，请直接登录"，
     * 而泛化的"用户已存在"给不出任何可操作信息。
     */
    USER_MOBILE_EXIST(200302, "该手机号已被注册", "user.mobile.duplicate",
            Module.USER, Category.CONFLICT),
    /**
     * 邮箱已被绑定（唯一键的最终判定）。
     */
    USER_EMAIL_EXIST(200303, "该邮箱已被绑定", "user.email.duplicate",
            Module.USER, Category.CONFLICT),
    NAME_PASSWORD_ERROR(200401, "账号名或登录密码不正确", "user.login.credential_invalid",
            Module.USER, Category.AUTH),
    VERIFY_CAPTCHA_ID_NOT_EXIST(200402, "校验验证码id不存在", "user.captcha.id_not_found",
            Module.USER, Category.AUTH),
    VERIFY_CAPTCHA_EXPIRED(200403, "验证码已失效，请重新获取", "user.captcha.expired",
            Module.USER, Category.AUTH),
    VERIFY_CAPTCHA_FAILED(200404, "验证码校验失败，请重新验证", "user.captcha.failed",
            Module.USER, Category.AUTH),
    /** 操作他人购票人（越权）。归属 AUTH 而非 NOT_FOUND，避免用"无权限"泄露资源是否存在。 */
    TICKET_USER_NO_AUTH(200405, "无权操作该购票人", "user.ticket_user.forbidden",
            Module.USER, Category.AUTH),
    USER_REGISTER_FREQUENCY(200501, "用户注册频繁", "user.register.rate_limited",
            Module.USER, Category.CONCURRENCY),
    MOBILE_ERROR_COUNT_TOO_MANY(200502, "手机号输入错误次数过多，请稍后重试",
            "user.mobile.locked", Module.USER, Category.CONCURRENCY),
    EMAIL_ERROR_COUNT_TOO_MANY(200503, "邮箱输入错误次数过多，请稍后重试",
            "user.email.locked", Module.USER, Category.CONCURRENCY),
    VERIFY_CAPTCHA_UNAVAILABLE(200601, "验证码服务暂不可用，请稍后重试",
            "user.captcha.unavailable", Module.USER, Category.DEPENDENCY),

    /* ==================== 30 节目 / 票档 / 座位 / 库存 ==================== */

    TICKET_COUNT_NOT_EXIST(300101, "购买票数量必须要存在", "program.ticket_count.missing",
            Module.PROGRAM, Category.PARAM),
    TICKET_COUNT_ERROR(300102, "购买票数量必须大于0", "program.ticket_count.invalid",
            Module.PROGRAM, Category.PARAM),
    PRICE_ERROR(300103, "入参的订单价格大于座位规定价格", "program.price.mismatch",
            Module.PROGRAM, Category.PARAM),
    SEAT_ID_EMPTY(300104, "座位id为空", "program.seat.id_missing", Module.PROGRAM, Category.PARAM),
    SEAT_TICKET_CATEGORY_ID_EMPTY(300105, "座位的票档id为空", "program.seat.category_missing",
            Module.PROGRAM, Category.PARAM),
    SEAT_ROW_CODE_EMPTY(300106, "座位的rowCode为空", "program.seat.row_code_missing",
            Module.PROGRAM, Category.PARAM),
    SEAT_COL_CODE_EMPTY(300107, "座位的colCode为空", "program.seat.col_code_missing",
            Module.PROGRAM, Category.PARAM),
    SEAT_PRICE_EMPTY(300108, "座位价格为空", "program.seat.price_missing",
            Module.PROGRAM, Category.PARAM),
    START_DATE_TIME_NOT_EXIST(300109, "开始时间为空", "program.show_time.start_missing",
            Module.PROGRAM, Category.PARAM),
    END_DATE_TIME_NOT_EXIST(300110, "结束时间为空", "program.show_time.end_missing",
            Module.PROGRAM, Category.PARAM),
    PARAMETERS_CANNOT_BE_EMPTY(300111, "参数不允许都为空", "program.argument.all_empty",
            Module.PROGRAM, Category.PARAM),
    LOCK_SEAT_LIST_EMPTY(300112, "锁定的座位为空", "program.seat.lock_list_empty",
            Module.PROGRAM, Category.PARAM),
    SEAT_UPDATE_REL_COUNT_NOT_EQUAL_PRESET_COUNT(300113, "座位数据更新数量与预设数量不一致",
            "program.seat.update_count_mismatch", Module.PROGRAM, Category.PARAM),
    UPDATE_TICKET_CATEGORY_COUNT_NOT_CORRECT(300114, "更新票档数量不正确",
            "program.ticket_category.count_invalid", Module.PROGRAM, Category.PARAM),
    PROGRAM_GROUP_NOT_EXIST(300201, "节目分组不存在", "program.group.not_found",
            Module.PROGRAM, Category.NOT_FOUND),
    PROGRAM_NOT_EXIST(300202, "节目不存在", "program.program.not_found",
            Module.PROGRAM, Category.NOT_FOUND),
    SEAT_NOT_EXIST(300203, "座位不存在", "program.seat.not_found", Module.PROGRAM, Category.NOT_FOUND),
    /** 票档不存在。 */
    TICKET_CATEGORY_NOT_EXIST(300204, "票档不存在", "program.ticket_category.not_found",
            Module.PROGRAM, Category.NOT_FOUND),
    PROGRAM_SHOW_TIME_NOT_EXIST(300205, "节目演出时间不存在", "program.show_time.not_found",
            Module.PROGRAM, Category.NOT_FOUND),
    SEAT_LOCK(300301, "座位已锁定", "program.seat.locked", Module.PROGRAM, Category.CONFLICT),
    SEAT_SOLD(300302, "座位已售卖", "program.seat.sold", Module.PROGRAM, Category.CONFLICT),
    SEAT_OCCUPY(300303, "座位已占用", "program.seat.occupied", Module.PROGRAM, Category.CONFLICT),
    SEAT_IS_NOT_NOT_SOLD(300304, "座位不是未售卖", "program.seat.not_available",
            Module.PROGRAM, Category.CONFLICT),
    SEAT_IS_NOT_NOT_LOCK(300305, "座位不是锁定", "program.seat.not_locked",
            Module.PROGRAM, Category.CONFLICT),
    /**
     * 入参里的 sellStatus 非法（既不是"已售卖"也不是"未售卖"）。
     * <p>
     * 归 PARAM 而不是 CONFLICT：这是调用方传错了值，重试同一份入参永远不会成功。
     * 与下面的 {@link #SEAT_STATUS_NOT_ALLOWED} 区分："你传错了"要改代码/调用方，
     * "座位现在不是这个状态"是并发仲裁的正常结果，两者在日志与告警里必须可区分。
     */
    SEAT_OPERATE_IS_NOT_NOT_SOLD_OR_SOLD(300115, "座位操作状态只能是售卖或者未售卖",
            "program.seat.operate_status_invalid", Module.PROGRAM, Category.PARAM),
    /**
     * 运行期座位当前状态不允许这次操作（如退款回滚时座位已不在可回滚状态）。
     * <p>
     * 这是并发仲裁的结果，不是调用方传错：同一份入参在座位就位时是能成功的。
     */
    SEAT_STATUS_NOT_ALLOWED(300310, "座位当前状态不允许该操作",
            "program.seat.status_not_allowed", Module.PROGRAM, Category.CONFLICT),
    TICKET_REMAIN_NUMBER_NOT_SUFFICIENT(300307, "余票数量不足",
            "program.ticket.remain_insufficient", Module.PROGRAM, Category.CONFLICT),
    SEAT_DUPLICATE(300308, "座位重复", "program.seat.duplicate", Module.PROGRAM, Category.CONFLICT),
    PROGRAM_NOT_ALLOW_CHOOSE_SEAT(300309, "此节目不允许选择座位",
            "program.seat.choose_forbidden", Module.PROGRAM, Category.CONFLICT),
    PER_ORDER_PURCHASE_COUNT_OVER_LIMIT(300501, "该订单购买数量大于限制",
            "program.limit.per_order", Module.PROGRAM, Category.CONCURRENCY),
    PER_ACCOUNT_PURCHASE_COUNT_OVER_LIMIT(300502, "该账户购买数量大于限制",
            "program.limit.per_account", Module.PROGRAM, Category.CONCURRENCY),
    /**
     * 缓存重建时等锁超时。
     * <p>
     * 归 DEPENDENCY（可重试）：并发加载同一份缓存的另一个请求卡住了，几百毫秒后自行恢复。
     */
    CACHE_LOAD_LOCK_TIMEOUT(300601, "系统繁忙，请稍后重试", "program.cache.lock_timeout",
            Module.PROGRAM, Category.DEPENDENCY),
    /**
     * 座位/余票缓存整段缺失（缓存过期、被 reset 或被清空后的重建窗口）。
     * <p>
     * 这不是"座位不存在"，而是派生缓存没准备好。归 DEPENDENCY（可重试）：调用方应重建缓存后重试，
     * 当成业务失败会让下单在缓存冷启动期间 100% 失败。重建前提由 Lua 侧保证（无在途锁定）。
     */
    CACHE_NOT_READY(300602, "系统繁忙，请稍后重试", "program.cache.not_ready",
            Module.PROGRAM, Category.DEPENDENCY),
    PROGRAM_ORDER_STRATEGY_NOT_EXIST(300603, "创建订单策略不存在",
            "program.order_strategy.not_found", Module.PROGRAM, Category.DEPENDENCY),
    WAITING_ROOM_REQUIRED(300510, "请先进入虚拟排队室获取准入通行证",
            "program.waiting_room.required", Module.PROGRAM, Category.CONCURRENCY),

    /* ==================== 40 订单 ==================== */

    TICKET_USER_COUNT_UNEQUAL_SEAT_COUNT(400101, "购票人数量和要购买的座位数量不相等",
            "order.ticket_user.count_mismatch", Module.ORDER, Category.PARAM),
    TICKET_USER_ID_REPEAT(400102, "购票人id重复", "order.ticket_user.duplicate",
            Module.ORDER, Category.PARAM),
    USER_ID_AND_ORDER_NUMBER_NOT_EXIST(400103, "用户id和订单编号不能同时不存在",
            "order.argument.identity_missing", Module.ORDER, Category.PARAM),
    ORDER_NOT_EXIST(400201, "订单不存在", "order.order.not_found", Module.ORDER, Category.NOT_FOUND),
    TICKET_USER_ORDER_NOT_EXIST(400202, "购票人订单不存在", "order.ticket_user.not_found",
            Module.ORDER, Category.NOT_FOUND),
    ORDER_EXIST(400301, "订单存在", "order.order.duplicate", Module.ORDER, Category.CONFLICT),
    ORDER_CANCEL(400302, "订单已取消", "order.order.cancelled", Module.ORDER, Category.CONFLICT),
    ORDER_PAY(400303, "订单已支付", "order.order.paid", Module.ORDER, Category.CONFLICT),
    ORDER_REFUND(400304, "订单已退单", "order.order.refunded", Module.ORDER, Category.CONFLICT),
    ORDER_REFUNDING(400305, "订单退款中，当前操作不允许", "order.order.refunding",
            Module.ORDER, Category.CONFLICT),
    CAN_NOT_CANCEL(400306, "订单不是未支付状态不能取消", "order.cancel.status_not_permitted",
            Module.ORDER, Category.CONFLICT),
    OPERATE_ORDER_STATUS_NOT_PERMIT(400307, "操作订单状态不允许",
            "order.transition.not_permitted", Module.ORDER, Category.CONFLICT),
    REFUND_ORDER_STATUS_NOT_PERMIT(400308, "订单状态不允许退款",
            "order.refund.status_not_permitted", Module.ORDER, Category.CONFLICT),
    /**
     * 条件更新未命中：本次状态迁移没抢到（状态已被另一条流程改掉）。
     * <p>
     * <b>归 CONFLICT 而不是 CONCURRENCY</b>：它属于并发仲裁的正常结果、且重试不会成功
     * （调用方必须按订单最新状态决定后续动作，例如支付回调发现订单已被取消就转退款）。
     * 归 CONCURRENCY 会让 {@link Category#isRetryable()} 把它判成可重试，与该错误重试不会成功的语义冲突。
     */
    ORDER_STATUS_CHANGED(400309, "订单状态已被其他流程变更", "order.status.concurrent_change",
            Module.ORDER, Category.CONFLICT),
    ORDER_CANCEL_ERROR(400701, "订单取消失败", "order.cancel.failed", Module.ORDER, Category.INCONSISTENCY),
    /**
     * 渠道已确认收款，但本地订单状态没能落库（事务失败/回滚）。
     * <p>
     * 绝不能被当成成功：钱到了、订单却停在未支付。只能如实报错让调用方重试，最终由对账收敛。
     */
    ORDER_STATUS_UPDATE_ERROR(400702, "订单状态更新失败，请稍后重试",
            "order.status.persist_failed", Module.ORDER, Category.INCONSISTENCY),
    ORDER_LOCK_STATE_CONFLICT(400703, "订单锁座状态冲突", "order.lock.state_conflict",
            Module.ORDER, Category.INCONSISTENCY),

    /* ==================== 50 支付 / 退款 ==================== */

    PAY_PRICE_NOT_EQUAL_ORDER_PRICE(500101, "支付金额和订单金额不一致",
            "pay.amount.mismatch", Module.PAY, Category.PARAM),
    REFUND_AMOUNT_GREATER_THAN_PAY_AMOUNT(500102, "退款金额大于支付金额",
            "pay.refund.amount_exceeded", Module.PAY, Category.PARAM),
    PAY_STRATEGY_NOT_EXIST(500201, "此支付策略不存在", "pay.strategy.not_found",
            Module.PAY, Category.NOT_FOUND),
    PAY_CHANNEL_NOT_EXIST(500202, "支付方式不存在", "pay.channel.not_found",
            Module.PAY, Category.NOT_FOUND),
    PAY_BILL_NOT_EXIST(500203, "账单不存在", "pay.bill.not_found", Module.PAY, Category.NOT_FOUND),
    REFUND_APPLY_NOT_EXIST(500204, "退款申请不存在", "pay.refund_apply.not_found",
            Module.PAY, Category.NOT_FOUND),
    PAY_BILL_IS_NOT_NO_PAY(500301, "此账单不是未支付状态", "pay.bill.not_unpaid",
            Module.PAY, Category.CONFLICT),
    PAY_BILL_IS_NOT_PAY_STATUS(500302, "账单不是已支付状态", "pay.bill.not_paid",
            Module.PAY, Category.CONFLICT),
    REFUND_APPLY_STATUS_NOT_PERMIT(500303, "退款申请状态不允许该操作",
            "pay.refund_apply.status_not_permitted", Module.PAY, Category.CONFLICT),
    ALIPAY_TRADE_STATUS_NOT_EXIST(500601, "支付宝支付状态未知", "pay.alipay.status_unknown",
            Module.PAY, Category.DEPENDENCY),
    PAY_TRADE_CHECK_ERROR(500602, "支付状态检查错误", "pay.trade_check.failed",
            Module.PAY, Category.DEPENDENCY),
    PAY_ERROR(500701, "支付异常", "pay.pay.failed", Module.PAY, Category.INCONSISTENCY),
    REFUND_ERROR(500702, "退款异常", "pay.refund.failed", Module.PAY, Category.INCONSISTENCY),
    /**
     * 账单退款在途，不允许再发起退款。
     * <p>
     * 归 CONFLICT（不可重试）：钱已经在退的路上，重试只会重复申请；调用方应等确认任务收敛。
     */
    REFUNDING_NOT_ALLOWED(500304, "该账单正在退款中，请勿重复申请", "pay.refund.in_flight",
            Module.PAY, Category.CONFLICT),

    /* ==================== 60 票务 / 购票人 ==================== */

    TICKET_SIGNATURE_INVALID(600101, "票面签名无效", "ticket.signature.invalid",
            Module.TICKET, Category.PARAM),
    TICKET_USER_EMPTY(600201, "此购票人不存在", "ticket.ticket_user.not_found",
            Module.TICKET, Category.NOT_FOUND),
    TICKET_NOT_EXIST(600202, "票不存在", "ticket.ticket.not_found", Module.TICKET, Category.NOT_FOUND),
    TICKET_USER_EXIST(600301, "此购票人已存在", "ticket.ticket_user.duplicate",
            Module.TICKET, Category.CONFLICT),
    /** 已核销：闸机重复扫码应按幂等成功返回，不是错误。 */
    TICKET_ALREADY_VERIFIED(600302, "票已核销", "ticket.ticket.verified", Module.TICKET, Category.CONFLICT),
    /**
     * 票面已作废（退款/取消收尾时置 verify_status=3）。
     * <p>
     * 与 {@link #TICKET_ALREADY_VERIFIED} 分开：已核销代表"人已入场"（幂等放行），
     * 已作废代表"这张票不再有效"（必须拦）。同一个码表达两件事时，闸机端无法区分。
     */
    TICKET_VOID(600303, "票已作废", "ticket.ticket.void", Module.TICKET, Category.CONFLICT),
    /**
     * 订单已取消/已退款/退款中，票面不可核销。
     * <p>
     * 票面作废是异步/补偿执行的，闸机必须按订单状态再挡一道。
     */
    TICKET_ORDER_NOT_ACTIVE(600304, "订单已取消或已退款，票面不可核销",
            "ticket.order.not_active", Module.TICKET, Category.CONFLICT),

    /* ==================== 70 消息 ==================== */

    MESSAGE_NOT_EXIST(700201, "消息不存在", "message.message.not_found",
            Module.MESSAGE, Category.NOT_FOUND),
    MESSAGE_TYPE_NOT_EXIST(700202, "消息类型不存在", "message.type.not_found",
            Module.MESSAGE, Category.NOT_FOUND),
    /** 延迟队列消息体为空/无法解析：抛出去才会走框架的重试→死信，直接 return 等于消息静默消失。 */
    MESSAGE_CONTENT_INVALID(700203, "消息内容无效，无法解析", "message.content.invalid",
            Module.MESSAGE, Category.NOT_FOUND),

    /* ==================== 90 系统级兜底 ==================== */

    /**
     * 系统级兜底错误。
     * <p>
     * 不实现 {@code Reasoned} 的失败一律映射到本码。
     */
    SYSTEM_ERROR(900901, "系统异常，请稍后重试", "system.error.internal", Module.SYSTEM, Category.INTERNAL),
    ;

    private final Integer code;

    private final String msg;

    private final String reason;

    private final Module module;

    private final Category category;

    BaseCode(Integer code, String msg, String reason, Module module, Category category) {
        assertConsistent(code, module, category);
        this.code = code;
        this.msg = msg == null ? "" : msg;
        this.reason = reason;
        this.module = module;
        this.category = category;
    }

    /**
     * 构造期自检：模块位/类别位必须与枚举声明一致，序号必须落在 01-99。
     * <p>
     * 放在构造器里（而不是测试里）是有意的：写错一个数字，类加载阶段就失败，
     * 不存在"测试没跑到所以没发现"的可能。
     */
    private static void assertConsistent(Integer code, Module module, Category category) {
        if (code == null) {
            throw new IllegalStateException("BaseCode 的 code 不能为 null");
        }
        if (code == 0) {
            if (module != Module.NONE || category != Category.SUCCESS) {
                throw new IllegalStateException("成功码必须是 Module.NONE + Category.SUCCESS");
            }
            return;
        }
        if (code < 0) {
            throw new IllegalStateException("错误码不允许为负数：" + code);
        }
        int moduleBits = code / 10000;
        int categoryBits = (code / 100) % 100;
        int seqBits = code % 100;
        if (moduleBits != module.getCode()) {
            throw new IllegalStateException("码 " + code + " 的模块位 " + moduleBits
                    + " 与声明 " + module + "(" + module.getCode() + ") 不一致");
        }
        if (categoryBits != category.getCode()) {
            throw new IllegalStateException("码 " + code + " 的类别位 " + categoryBits
                    + " 与声明 " + category + "(" + category.getCode() + ") 不一致");
        }
        if (seqBits < 1) {
            throw new IllegalStateException("码 " + code + " 的序号位必须从 01 开始");
        }
    }

    /** 启动期校验：码值唯一、reason 唯一。 */
    static {
        Map<Integer, BaseCode> byCode = new HashMap<>();
        Set<String> reasons = new HashSet<>();
        for (BaseCode baseCode : values()) {
            BaseCode previous = byCode.put(baseCode.code, baseCode);
            if (previous != null) {
                throw new IllegalStateException("错误码重复：" + baseCode.code
                        + " 同时被 " + previous.name() + " 与 " + baseCode.name() + " 使用");
            }
            if (baseCode.reason == null || baseCode.reason.isBlank()) {
                throw new IllegalStateException("错误码缺少 reason：" + baseCode.name());
            }
            if (!reasons.add(baseCode.reason)) {
                throw new IllegalStateException("reason 重复：" + baseCode.reason
                        + "（同一语义不应有两个码）");
            }
        }
    }

    public Integer getCode() {
        return this.code;
    }

    public String getMsg() {
        return this.msg == null ? "" : this.msg;
    }

    /**
     * 稳定不变的字符串标识（对应 AIP-193 的 reason），用于日志/对外暴露/前端判类。
     *
     * @return reason 字符串
     */
    public String getReason() {
        return this.reason;
    }

    public Module getModule() {
        return this.module;
    }

    public Category getCategory() {
        return this.category;
    }

    /**
     * 是否值得重试（由类别派生，无需手写可重试码集合）。
     * <p>
     * 只有"并发争抢/限额"与"外部依赖暂不可用"会自愈；参数错、资源不存在、状态冲突重试都不会变。
     *
     * @return true 表示可按退避策略重试
     */
    public boolean isRetryable() {
        return this.category.isRetryable();
    }

    /**
     * 是否需要前端跳登录（会话类问题）。
     *
     * @return true 表示错误类别为 AUTH
     */
    public boolean isSessionInvalid() {
        return this.category == Category.AUTH;
    }

    public static String getMsg(Integer code) {
        BaseCode baseCode = getRc(code);
        return baseCode == null ? "" : baseCode.getMsg();
    }

    public static BaseCode getRc(Integer code) {
        if (code == null) {
            return null;
        }
        for (BaseCode re : values()) {
            if (re.code.intValue() == code.intValue()) {
                return re;
            }
        }
        return null;
    }

    /**
     * 按 reason 反查（用于跨语言/日志回溯）。
     *
     * @param reason 稳定字符串标识
     * @return 对应错误码；不存在返回 null
     */
    public static BaseCode getByReason(String reason) {
        if (reason == null) {
            return null;
        }
        for (BaseCode re : values()) {
            if (re.reason.equals(reason)) {
                return re;
            }
        }
        return null;
    }

    /**
     * 从任意码值推断客户端行为类别；未知码按 {@link Category#INTERNAL} 处理（不重试、告警）。
     * <p>
     * 供前端/其它语言在没有枚举定义时按位解析使用。
     *
     * @param code 错误码，可为 null
     * @return 客户端行为类别，未知码返回 {@link Category#INTERNAL}
     */
    public static Category categoryOf(Integer code) {
        BaseCode baseCode = getRc(code);
        if (baseCode != null) {
            return baseCode.getCategory();
        }
        if (code == null) {
            return Category.INTERNAL;
        }
        int categoryBits = (code / 100) % 100;
        return Category.fromCode(categoryBits);
    }

    /**
     * 错误码模块位：决定"该找哪个服务"。
     */
    public enum Module {

        /** 仅成功码使用。 */
        NONE(0),
        /** 网关：鉴权、限流、路由。 */
        GATEWAY(10),
        /** 框架/中间件：锁、Redis、Spring 装配、通用组件。 */
        FRAMEWORK(11),
        /** 通用/身份：参数、token、RPC 结果。 */
        COMMON(12),
        /** 用户：账号、验证码、注册登录、购票人权限。 */
        USER(20),
        /** 节目/票档/座位/库存。 */
        PROGRAM(30),
        /** 订单：建单、状态迁移、取消。 */
        ORDER(40),
        /** 支付/退款：账单、退款单、渠道。 */
        PAY(50),
        /** 票务：出票、核销、票面签名。 */
        TICKET(60),
        /** 消息：可靠消息、对账记录。 */
        MESSAGE(70),
        /** 系统级兜底。 */
        SYSTEM(90);

        private final int code;

        Module(int code) {
            this.code = code;
        }

        public int getCode() {
            return this.code;
        }
    }

    /**
     * 错误码类别位：<b>这是客户端契约</b>——决定"客户端该怎么办"。
     */
    public enum Category {

        /** 0 成功。 */
        SUCCESS(0, false),
        /** 01 参数缺失/非法：提示用户改正，不重试。 */
        PARAM(1, false),
        /** 02 资源不存在：提示，不重试。 */
        NOT_FOUND(2, false),
        /** 03 状态冲突/已存在：刷新后由用户重试，不要自动重试。 */
        CONFLICT(3, false),
        /** 04 未登录/无权限/签名无效：前端跳登录。 */
        AUTH(4, false),
        /** 05 并发争抢/限流/限额：指数退避重试，可自愈。 */
        CONCURRENCY(5, true),
        /** 06 外部依赖暂不可用（缓存未就绪/下游超时/渠道异常）：短退避重试。 */
        DEPENDENCY(6, true),
        /** 07 状态更新失败/数据不一致：不重试，需人工核对。 */
        INCONSISTENCY(7, false),
        /** 08 路由不存在/内部接口封禁：不重试。 */
        ROUTE(8, false),
        /** 09 未分类内部错误：不重试，需告警。 */
        INTERNAL(9, false);

        private final int code;

        private final boolean retryable;

        Category(int code, boolean retryable) {
            this.code = code;
            this.retryable = retryable;
        }

        public int getCode() {
            return this.code;
        }

        public boolean isRetryable() {
            return retryable;
        }

        private static final Map<Integer, Category> BY_CODE;

        static {
            Map<Integer, Category> map = new HashMap<>();
            for (Category category : values()) {
                map.put(category.code, category);
            }
            BY_CODE = Collections.unmodifiableMap(map);
        }

        public static Category fromCode(int code) {
            return BY_CODE.getOrDefault(code, INTERNAL);
        }
    }
}