package com.ticketflow.service;

import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.domain.WaitlistMatchResult;
import com.ticketflow.dto.WaitlistCancelDto;
import com.ticketflow.dto.WaitlistCreateDto;
import com.ticketflow.entity.WaitlistOrder;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.WaitlistOrderMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.toolkit.UidGenerator;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 候补订单服务：创建、取消、列表与暗池队列维护。
 */
@Service
@RequiredArgsConstructor
public class WaitlistOrderService {

    private static final RedisScript<Long> ZADD_SCRIPT = new DefaultRedisScript<>(
            "redis.call('ZADD', KEYS[1], ARGV[1], ARGV[2]); return 1", Long.class);
    private static final RedisScript<Long> ZREM_SCRIPT = new DefaultRedisScript<>(
            "return redis.call('ZREM', KEYS[1], ARGV[1])", Long.class);
    private static final long DEFAULT_EXPIRE_MINUTES = 30L;

    private final WaitlistOrderMapper waitlistOrderMapper;
    private final UidGenerator uidGenerator;
    private final RedisCache redisCache;

    public Long create(Long userId, WaitlistCreateDto dto) {
        if (dto == null || dto.getProgramId() == null || dto.getTicketCategoryId() == null) {
            throw new TicketFlowFrameException(BaseCode.ARGUMENT_EMPTY);
        }
        int count = dto.getTicketCount() == null || dto.getTicketCount() <= 0 ? 1 : dto.getTicketCount();
        boolean requireContiguous = Boolean.TRUE.equals(dto.getRequireContiguous());
        long waitlistNo = uidGenerator.getOrderNumber(userId);
        long preGeneratedOrderNumber = uidGenerator.getOrderNumber(userId);
        long nowMs = System.currentTimeMillis();
        long expireMinutes = dto.getExpireMinutes() == null || dto.getExpireMinutes() <= 0
                ? DEFAULT_EXPIRE_MINUTES : dto.getExpireMinutes();
        Date now = new Date(nowMs);
        WaitlistOrder order = new WaitlistOrder();
        order.setId(uidGenerator.getUid());
        order.setWaitlistNo(waitlistNo);
        order.setUserId(userId);
        order.setProgramId(dto.getProgramId());
        order.setTicketCategoryId(dto.getTicketCategoryId());
        order.setTicketCount(count);
        order.setRequireContiguous(requireContiguous ? 1 : 0);
        order.setTicketUserIds(dto.getTicketUserIds() == null ? null : JSON.toJSONString(dto.getTicketUserIds()));
        order.setTotalAmount(dto.getTotalAmount() == null ? BigDecimal.ZERO : dto.getTotalAmount());
        order.setWaitlistStatus(1);
        order.setExpireTime(new Date(nowMs + TimeUnit.MINUTES.toMillis(expireMinutes)));
        order.setCreateTime(now);
        order.setEditTime(now);
        waitlistOrderMapper.insert(order);

        String member = waitlistNo + ":" + userId + ":" + count + ":" + (requireContiguous ? 1 : 0)
                + ":" + preGeneratedOrderNumber;
        RedisKeyBuild zsetKey = zsetKey(dto.getProgramId(), dto.getTicketCategoryId());
        redisCache.executeScript(ZADD_SCRIPT, List.of(zsetKey.getRelKey()),
                String.valueOf(nowMs * 1000L), member);
        return waitlistNo;
    }

    public boolean cancel(Long userId, WaitlistCancelDto dto) {
        if (dto == null || dto.getWaitlistNo() == null) {
            throw new TicketFlowFrameException(BaseCode.ARGUMENT_EMPTY);
        }
        WaitlistOrder order = waitlistOrderMapper.selectOne(Wrappers.lambdaQuery(WaitlistOrder.class)
                .eq(WaitlistOrder::getWaitlistNo, dto.getWaitlistNo()));
        if (Objects.isNull(order) || !Objects.equals(order.getUserId(), userId)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        if (!Objects.equals(order.getWaitlistStatus(), 1)) {
            return false;
        }
        waitlistOrderMapper.update(null, Wrappers.lambdaUpdate(WaitlistOrder.class)
                .eq(WaitlistOrder::getWaitlistNo, order.getWaitlistNo())
                .eq(WaitlistOrder::getUserId, userId)
                .eq(WaitlistOrder::getWaitlistStatus, 1)
                .set(WaitlistOrder::getWaitlistStatus, 4)
                .set(WaitlistOrder::getEditTime, new Date()));
        removeFromQueue(order);
        return true;
    }

    public List<WaitlistOrder> list(Long userId) {
        return waitlistOrderMapper.selectList(Wrappers.lambdaQuery(WaitlistOrder.class)
                .eq(WaitlistOrder::getUserId, userId)
                .orderByDesc(WaitlistOrder::getCreateTime));
    }

    public int expireDueOrders() {
        List<WaitlistOrder> expired = waitlistOrderMapper.selectExpired(new Date(), 100);
        int count = 0;
        for (WaitlistOrder order : expired) {
            int rows = waitlistOrderMapper.update(null, Wrappers.lambdaUpdate(WaitlistOrder.class)
                    .eq(WaitlistOrder::getWaitlistNo, order.getWaitlistNo())
                    .eq(WaitlistOrder::getWaitlistStatus, 1)
                    .set(WaitlistOrder::getWaitlistStatus, 3)
                    .set(WaitlistOrder::getEditTime, new Date()));
            if (rows > 0) {
                removeFromQueue(order);
                count++;
            }
        }
        return count;
    }

    public RedisKeyBuild zsetKey(Long programId, Long ticketCategoryId) {
        return RedisKeyBuild.createRedisKey(RedisKeyManage.WAITLIST_ZSET, programId, ticketCategoryId);
    }

    private void removeFromQueue(WaitlistOrder order) {
        redisCache.executeScript(ZREM_SCRIPT,
                List.of(zsetKey(order.getProgramId(), order.getTicketCategoryId()).getRelKey()),
                String.valueOf(order.getWaitlistNo()));
    }

    /**
     * 暗池撮合命中后更新候补终态与兑现订单号。
     */
    public void markFulfilled(List<WaitlistMatchResult> matches, Long programId, Long ticketCategoryId) {
        if (matches == null || matches.isEmpty()) {
            return;
        }
        for (WaitlistMatchResult match : matches) {
            if (match.getWaitlistNo() == null) {
                continue;
            }
            waitlistOrderMapper.update(null, Wrappers.lambdaUpdate(WaitlistOrder.class)
                    .eq(WaitlistOrder::getWaitlistNo, match.getWaitlistNo())
                    .eq(WaitlistOrder::getWaitlistStatus, 1)
                    .set(WaitlistOrder::getWaitlistStatus, 2)
                    .set(WaitlistOrder::getFulfilledOrderNumber, match.getOrderNumber())
                    .set(WaitlistOrder::getEditTime, new Date()));
        }
    }
}
