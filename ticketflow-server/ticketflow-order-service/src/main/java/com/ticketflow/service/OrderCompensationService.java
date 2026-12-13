package com.ticketflow.service;

import cn.hutool.core.collection.CollectionUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.domain.DiscardOrder;
import com.ticketflow.domain.OrderCreateMq;
import com.ticketflow.domain.PendingOrder;
import com.ticketflow.entity.Order;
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

    private static final long PENDING_WINDOW_MS = 60_000L;
    private static final long PENDING_LOCK_FORCE_DECIDE_MS = 3 * 60_000L;
    private static final int COMPENSATION_BATCH_SIZE = 200;

    private final RedisCache redisCache;
    private final OrderService orderService;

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
