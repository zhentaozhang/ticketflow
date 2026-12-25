package com.ticketflow.order.service.waitlist;

import com.ticketflow.order.service.ticket.TicketService;

import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.contract.domain.WaitlistMatchResult;
import com.ticketflow.order.dto.WaitlistCancelDto;
import com.ticketflow.order.dto.WaitlistCreateDto;
import com.ticketflow.contract.client.PayClient;
import com.ticketflow.contract.dto.WaitlistPayBillDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.order.entity.WaitlistOrder;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import org.springframework.transaction.annotation.Transactional;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.order.mapper.WaitlistOrderMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.idgenerator.UidGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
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
@Slf4j
@Service
@RequiredArgsConstructor
public class WaitlistOrderService {

    private static final RedisScript<Long> ZADD_SCRIPT = createLongScript("lua/waitlistZadd.lua");
    private static final RedisScript<Long> ZREM_SCRIPT = createLongScript("lua/waitlistZrem.lua");
    /** 候补默认有效期：30 分钟未兑现自动过期。 */
    private static final long DEFAULT_EXPIRE_MINUTES = 30L;

    private final WaitlistOrderMapper waitlistOrderMapper;
    private final UidGenerator uidGenerator;
    private final RedisCache redisCache;
    private final OrderMapper orderMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;
    private final TicketService ticketService;
    private final PayClient payClient;

    public Long create(Long userId, WaitlistCreateDto dto) {
        if (dto == null || dto.getProgramId() == null || dto.getTicketCategoryId() == null) {
            throw new TicketFlowFrameException(BaseCode.ARGUMENT_EMPTY);
        }
        int count = dto.getTicketCount() == null || dto.getTicketCount() <= 0 ? 1 : dto.getTicketCount();
        boolean requireContiguous = Boolean.TRUE.equals(dto.getRequireContiguous());
        long waitlistNo = uidGenerator.getOrderNumber(userId);
        // 预生成正式订单号随候补入队，暗池撮合时直接复用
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

        // member 格式：waitlistNo:userId:count:requireContiguous:preGeneratedOrderNumber
        String member = waitlistNo + ":" + userId + ":" + count + ":" + (requireContiguous ? 1 : 0)
                + ":" + preGeneratedOrderNumber;
        RedisKeyBuild zsetKey = zsetKey(dto.getProgramId(), dto.getTicketCategoryId());
        // score 用微秒时间戳，同一毫秒内的候补也能保持入队顺序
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
        // CAS 只取消仍待兑现的候补，避免覆盖已兑现/已过期终态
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
            // 只有 CAS 置过期成功才出队，避免并发兑现的记录被误移出队列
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
     * 暗池撮合命中后：创建已支付正式订单、出票，并更新候补终态与兑现订单号。
     */
    @Transactional(rollbackFor = Exception.class)
    public void markFulfilled(List<WaitlistMatchResult> matches, Long programId, Long ticketCategoryId) {
        if (matches == null || matches.isEmpty()) {
            return;
        }
        for (WaitlistMatchResult match : matches) {
            if (match.getWaitlistNo() == null || match.getOrderNumber() == null) {
                continue;
            }
            WaitlistOrder waitlist = waitlistOrderMapper.selectOne(Wrappers.lambdaQuery(WaitlistOrder.class)
                    .eq(WaitlistOrder::getWaitlistNo, match.getWaitlistNo())
                    .eq(WaitlistOrder::getWaitlistStatus, 1));
            if (waitlist == null) {
                continue;
            }
            List<Long> ticketUserIds = parseTicketUserIds(waitlist.getTicketUserIds());
            List<Long> seatIds = match.getSeatIds() == null ? List.of() : match.getSeatIds();
            if (seatIds.isEmpty()) {
                continue;
            }
            Date now = new Date();
            Order order = new Order();
            order.setId(uidGenerator.getUid());
            order.setOrderNumber(match.getOrderNumber());
            order.setIdentifierId(uidGenerator.getUid());
            order.setProgramId(programId);
            order.setUserId(waitlist.getUserId());
            order.setProgramPermitChooseSeat(1);
            order.setDistributionMode("电子票");
            order.setTakeTicketMode("请使用购票人身份证直接入场");
            order.setOrderPrice(waitlist.getTotalAmount());
            order.setOrderStatus(OrderStatus.PAY.getCode());
            order.setCreateOrderTime(now);
            order.setPayOrderTime(now);
            orderMapper.insert(order);

            List<OrderTicketUser> ticketUsers = new java.util.ArrayList<>();
            for (int i = 0; i < seatIds.size(); i++) {
                OrderTicketUser ticketUser = new OrderTicketUser();
                ticketUser.setId(uidGenerator.getUid());
                ticketUser.setOrderNumber(match.getOrderNumber());
                ticketUser.setProgramId(programId);
                ticketUser.setUserId(waitlist.getUserId());
                ticketUser.setTicketUserId(i < ticketUserIds.size() ? ticketUserIds.get(i) : 0L);
                ticketUser.setSeatId(seatIds.get(i));
                ticketUser.setTicketCategoryId(ticketCategoryId);
                ticketUser.setOrderPrice(waitlist.getTotalAmount());
                ticketUser.setPayOrderPrice(waitlist.getTotalAmount());
                ticketUser.setOrderStatus(OrderStatus.PAY.getCode());
                ticketUser.setCreateOrderTime(now);
                ticketUser.setPayOrderTime(now);
                orderTicketUserMapper.insert(ticketUser);
                ticketUsers.add(ticketUser);
            }
            ticketService.issueForPaidOrder(order, ticketUsers);

            // 账单登记是附加留痕：失败不回滚已出票的正式订单，只告警
            try {
                WaitlistPayBillDto payBillDto = new WaitlistPayBillDto();
                payBillDto.setOrderNumber(String.valueOf(match.getOrderNumber()));
                payBillDto.setAmount(waitlist.getTotalAmount());
                payBillDto.setSubject("候补订单兑现");
                payClient.recordWaitlistPaidBill(payBillDto);
            } catch (Exception e) {
                log.warn("候补兑现登记支付账单失败 orderNumber : {}", match.getOrderNumber(), e);
            }

            waitlistOrderMapper.update(null, Wrappers.lambdaUpdate(WaitlistOrder.class)
                    .eq(WaitlistOrder::getWaitlistNo, match.getWaitlistNo())
                    .eq(WaitlistOrder::getWaitlistStatus, 1)
                    .set(WaitlistOrder::getWaitlistStatus, 2)
                    .set(WaitlistOrder::getFulfilledOrderNumber, match.getOrderNumber())
                    .set(WaitlistOrder::getEditTime, now));
        }
    }

    private List<Long> parseTicketUserIds(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Long> ids = JSON.parseArray(json, Long.class);
            return ids == null ? List.of() : ids;
        } catch (Exception e) {
            return List.of();
        }
    }

    private static RedisScript<Long> createLongScript(String path) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource(path));
        script.setResultType(Long.class);
        return script;
    }
}
