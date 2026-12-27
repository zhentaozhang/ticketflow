package com.ticketflow.order.service.order;

import cn.hutool.core.collection.CollectionUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.domain.DiscardOrder;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.contract.domain.PendingOrder;
import com.ticketflow.order.entity.Order;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * DISCARD_ORDER / PENDING 队列补偿。
 * <p>
 * 每轮只取固定批次，逐条幂等裁决；单条失败保留记录，等下轮继续。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCompensationService {

    /** PENDING 记录的静默期：Kafka 消费可能只是慢，过早回滚会释放掉正在建单的座位。 */
    private static final long PENDING_WINDOW_MS = 60_000L;

    /**
     * 超过此时长仍未建单就放弃等待，强制回滚（连 DB 一起）。
     * 强制阶段已无法排除"消费侧马上建单"，所以打 error 日志交由人工核对。
     */
    private static final long PENDING_LOCK_FORCE_DECIDE_MS = 3 * 60_000L;

    /** 单轮处理上限：对账任务每分钟跑一次，宁可多轮消化，也不一次拉爆 Redis/DB。 */
    private static final int COMPENSATION_BATCH_SIZE = 200;

    private final RedisCache redisCache;
    private final OrderService orderService;

    /**
     * 回滚被丢弃订单的 Redis 扣减。
     * <p>
     * {@code resourceReleased} 为 true 表示写记录之前已经释放过（消费者主动丢弃时先回滚再落记录），
     * 这里只删记录、不再释放：座位可能已经被新订单锁走，重复释放等于凭空增加余票。
     */
    public void discardOrderCompensation(Long programId) {
        RedisKeyBuild discardOrderKey =
                RedisKeyBuild.createRedisKey(RedisKeyManage.DISCARD_ORDER, programId);
        Long length = redisCache.lenForList(discardOrderKey);
        if (length == null || length <= 0) {
            return;
        }
        List<DiscardOrder> discardOrderList = redisCache.rangeForList(
                discardOrderKey, 0, Math.min(length, COMPENSATION_BATCH_SIZE) - 1,
                DiscardOrder.class);
        if (CollectionUtil.isEmpty(discardOrderList)) {
            return;
        }
        for (DiscardOrder discardOrder : discardOrderList) {
            if (Objects.isNull(discardOrder) || Objects.isNull(discardOrder.getOrderCreateMq())) {
                continue;
            }
            try {
                if (!discardOrder.isResourceReleased()
                        && !orderService.rollbackProgramSeatByDiscard(discardOrder.getOrderCreateMq())) {
                    continue;
                }
                redisCache.removeForList(discardOrderKey, discardOrder, 1);
            } catch (Exception e) {
                log.error("DISCARD_ORDER 补偿回滚失败 节目id : {} 订单号 : {}",
                        programId, discardOrder.getOrderCreateMq().getOrderNumber(), e);
            }
        }
    }

    /**
     * 处理"发送超时但可能已建单"的 PENDING 记录，按年龄分两段裁决。
     * <p>
     * 1 分钟内不动；1~3 分钟只做被动回滚（{@code allowDbRelease=false}：Redis 仍有锁座信号就延后）；
     * 超过 3 分钟仍未建单才强制裁决，连 DB 一起回滚并告警。
     * 任何一步没裁决成功都保留记录、下一轮再来，不因单条失败丢数据。
     */
    public void pendingOrderCompensation(Long programId) {
        RedisKeyBuild pendingOrderKey =
                RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_CREATE_PENDING, programId);
        Long length = redisCache.lenForList(pendingOrderKey);
        if (length == null || length <= 0) {
            return;
        }
        List<PendingOrder> pendingOrderList = redisCache.rangeForList(
                pendingOrderKey, 0, Math.min(length, COMPENSATION_BATCH_SIZE) - 1,
                PendingOrder.class);
        if (CollectionUtil.isEmpty(pendingOrderList)) {
            return;
        }
        for (PendingOrder pendingOrder : pendingOrderList) {
            if (Objects.isNull(pendingOrder) || Objects.isNull(pendingOrder.getOrderCreateMq())) {
                continue;
            }
            OrderCreateMq orderCreateMq = pendingOrder.getOrderCreateMq();
            try {
                long age = System.currentTimeMillis() - orderCreateMq.getCreateOrderTime().getTime();
                if (age < PENDING_WINDOW_MS) {
                    continue;
                }
                boolean orderCreated = Objects.nonNull(redisCache.get(
                        RedisKeyBuild.createRedisKey(
                                RedisKeyManage.ORDER_MQ, orderCreateMq.getOrderNumber()), String.class))
                        || orderService.count(Wrappers.lambdaQuery(Order.class)
                        .eq(Order::getOrderNumber, orderCreateMq.getOrderNumber())) > 0;
                if (!orderCreated) {
                    if (age < PENDING_LOCK_FORCE_DECIDE_MS) {
                        if (!orderService.tryRollbackProgramSeatByDiscard(orderCreateMq, false)) {
                            continue;
                        }
                    } else {
                        log.error("PENDING 订单超过 {}ms 仍未建单，强制裁决并回滚座位，需人工核对 "
                                        + "programId : {} 订单号 : {}",
                                PENDING_LOCK_FORCE_DECIDE_MS, programId, orderCreateMq.getOrderNumber());
                        if (!orderService.rollbackProgramSeatByDiscard(orderCreateMq)) {
                            continue;
                        }
                    }
                }
                redisCache.removeForList(pendingOrderKey, pendingOrder, 1);
            } catch (Exception e) {
                log.error("PENDING 补偿处理异常 节目id : {} 订单号 : {}",
                        programId, orderCreateMq.getOrderNumber(), e);
            }
        }
    }

    /**
     * 判断该节目的丢弃订单补偿队列是否已空（{@code DISCARD_ORDER} 列表长度为 0 或不存在）。
     */
    public boolean isCompensationQueueEmpty(Long programId) {
        try {
            Long discardLength = redisCache.lenForList(
                    RedisKeyBuild.createRedisKey(RedisKeyManage.DISCARD_ORDER, programId));
            Long pendingLength = redisCache.lenForList(
                    RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_CREATE_PENDING, programId));
            return (discardLength == null || discardLength <= 0)
                    && (pendingLength == null || pendingLength <= 0);
        } catch (Exception e) {
            log.warn("查询对账补偿队列长度失败 programId : {}", programId, e);
            return false;
        }
    }
}
