package com.ticketflow.service;

import com.alibaba.fastjson.JSON;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.domain.OrderCreateMq;
import com.ticketflow.domain.PendingOrder;
import com.ticketflow.domain.PurchaseSeat;
import com.ticketflow.dto.OrderTicketUserCreateDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.messaging.CreateOrderSend;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.util.DateUtils;
import com.ticketflow.vo.ProgramVo;
import com.ticketflow.vo.SeatVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * 建单消息构建与 Kafka 可靠投递。
 * <p>
 * 发送成功即返回；发送失败回滚 Lua 扣减；等待超过 500ms 降级为 PENDING，
 * 由订单侧对账裁决，避免请求线程长时间阻塞。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProgramOrderMqService {

    private static final long KAFKA_SEND_AWAIT_MS = 500L;
    private static final String DEFAULT_PROGRAM_PICTURE =
            "https://ticketflow.com/pic/default.jpg";

    private final CreateOrderSend createOrderSend;
    private final ProgramService programService;
    private final RedisCache redisCache;
    private final ProgramOrderCompensationService compensationService;

    public OrderCreateMq buildCreateOrderParam(Long programId, Long userId, int ticketUserCount,
                                                List<SeatVo> purchaseSeatList,
                                                Long orderNumber,
                                                Integer orderVersion) {
        if (ticketUserCount != purchaseSeatList.size()) {
            throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
        }
        ProgramVo programVo = programService.getProgramAndShowLocalOnly(programId);
        OrderCreateMq orderCreateDto = new OrderCreateMq();
        orderCreateDto.setOrderNumber(orderNumber);
        orderCreateDto.setProgramId(programId);
        String picture = programVo.getItemPicture();
        orderCreateDto.setProgramItemPicture(picture == null || picture.trim().isEmpty()
                ? DEFAULT_PROGRAM_PICTURE : picture);
        orderCreateDto.setUserId(userId);
        orderCreateDto.setProgramTitle(programVo.getTitle());
        orderCreateDto.setProgramPlace(programVo.getPlace());
        orderCreateDto.setProgramShowTime(programVo.getShowTime());
        orderCreateDto.setProgramPermitChooseSeat(programVo.getPermitChooseSeat());
        orderCreateDto.setOrderPrice(purchaseSeatList.stream()
                .map(SeatVo::getPrice).reduce(BigDecimal.ZERO, BigDecimal::add));
        orderCreateDto.setCreateOrderTime(DateUtils.now());
        orderCreateDto.setOrderVersion(orderVersion);

        List<OrderTicketUserCreateDto> ticketUsers = new ArrayList<>();
        for (SeatVo seatVo : purchaseSeatList) {
            if (seatVo == null) {
                throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
            }
            OrderTicketUserCreateDto ticketUser = new OrderTicketUserCreateDto();
            ticketUser.setOrderNumber(orderNumber);
            ticketUser.setProgramId(programId);
            ticketUser.setUserId(userId);
            ticketUser.setTicketUserId(seatVo.getTicketUserId());
            ticketUser.setSeatId(seatVo.getId());
            ticketUser.setSeatInfo(seatVo.getRowCode() + "排" + seatVo.getColCode() + "列");
            ticketUser.setTicketCategoryId(seatVo.getTicketCategoryId());
            ticketUser.setOrderPrice(seatVo.getPrice());
            ticketUser.setCreateOrderTime(DateUtils.now());
            ticketUsers.add(ticketUser);
        }
        orderCreateDto.setOrderTicketUserCreateDtoList(ticketUsers);
        return orderCreateDto;
    }

    public String createOrderByMq(OrderCreateMq orderCreateMq, List<PurchaseSeat> purchaseSeatList) {
        final String orderNumber = String.valueOf(orderCreateMq.getOrderNumber());
        final AtomicReference<TicketFlowFrameException> sendFailureRef = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean degradedToPending = new AtomicBoolean(false);
        createOrderSend.sendMessage(JSON.toJSONString(orderCreateMq), sendResult -> {
            log.info("创建订单kafka发送消息成功 topic : {}", sendResult.getRecordMetadata().topic());
            latch.countDown();
        }, ex -> {
            log.error("创建订单kafka发送消息失败 error", ex);
            if (degradedToPending.get()) {
                log.warn("Kafka在超时降级后收到失败响应，交由PENDING对账任务处理，跳过即时回滚 orderNumber: {}",
                        orderCreateMq.getOrderNumber(), ex);
                latch.countDown();
                return;
            }
            List<SeatVo> purchaseSeatVoList = purchaseSeatList.stream()
                    .map(this::convertToSeatVo)
                    .collect(Collectors.toList());
            try {
                if (compensationService.seatsAllOwnedBy(
                        orderCreateMq.getOrderNumber(), orderCreateMq.getProgramId(), purchaseSeatVoList)) {
                    compensationService.rollbackProgramCache(
                            orderCreateMq.getProgramId(), orderCreateMq.getOrderNumber(),
                            purchaseSeatVoList, OrderStatus.CANCEL);
                    compensationService.rollbackAccountLimit(
                            orderCreateMq.getUserId(), orderCreateMq.getProgramId(), purchaseSeatVoList.size());
                } else {
                    // 座位已经不在本单名下（缓存重建/被回收/已被别的流程处理），座位不能再动；
                    // 但限购计数是本单在 Lua 里加上的，和座位归属无关 —— 不退就等于白吞用户额度
                    // 直到 TTL 到期，用户重复下单会被 50009 拒。
                    log.info("创建订单kafka发送失败但座位已不在锁定状态 只回退限购计数 orderNumber : {}",
                            orderCreateMq.getOrderNumber());
                    compensationService.rollbackAccountLimit(
                            orderCreateMq.getUserId(), orderCreateMq.getProgramId(), purchaseSeatVoList.size());
                }
            } catch (Exception rollbackEx) {
                log.error("创建订单kafka发送失败后回滚缓存异常 写入DISCARD_ORDER待对账 "
                                + "programId : {} orderNumber : {}",
                        orderCreateMq.getProgramId(), orderCreateMq.getOrderNumber(), rollbackEx);
                try {
                    compensationService.writeDiscardOrder(orderCreateMq, rollbackEx);
                } catch (Exception discardEx) {
                    log.error("写入DISCARD_ORDER失败 需人工处理 programId : {} orderNumber : {}",
                            orderCreateMq.getProgramId(), orderCreateMq.getOrderNumber(), discardEx);
                }
            }
            sendFailureRef.set(new TicketFlowFrameException(ex));
            latch.countDown();
        });
        try {
            if (!latch.await(KAFKA_SEND_AWAIT_MS, TimeUnit.MILLISECONDS)) {
                degradedToPending.set(true);
                log.warn("创建订单kafka发送消息等待超时 降级为已受理 orderNumber : {}",
                        orderCreateMq.getOrderNumber());
                writePendingOrder(orderCreateMq);
                return orderNumber;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            degradedToPending.set(true);
            log.error("createOrderByMq InterruptedException 降级为已受理 orderNumber : {}",
                    orderCreateMq.getOrderNumber(), e);
            writePendingOrder(orderCreateMq);
            return orderNumber;
        }
        TicketFlowFrameException failure = sendFailureRef.get();
        if (Objects.nonNull(failure)) {
            throw failure;
        }
        return orderNumber;
    }

    public void writePendingOrder(OrderCreateMq orderCreateMq) {
        try {
            RedisKeyBuild pendingKey = RedisKeyBuild.createRedisKey(
                    RedisKeyManage.ORDER_CREATE_PENDING, orderCreateMq.getProgramId());
            redisCache.rightPushForList(pendingKey, new PendingOrder(orderCreateMq));
            redisCache.expire(pendingKey, 7, TimeUnit.DAYS);
            compensationService.markProgramReconciliationDirty(orderCreateMq.getProgramId());
        } catch (Exception e) {
            log.error("创建订单kafka发送超时后写入 PENDING 失败 需人工处理 orderNumber : {}",
                    orderCreateMq.getOrderNumber(), e);
        }
    }

    private SeatVo convertToSeatVo(PurchaseSeat purchaseSeat) {
        if (purchaseSeat == null) {
            return null;
        }
        SeatVo seatVo = new SeatVo();
        seatVo.setId(purchaseSeat.getId());
        seatVo.setProgramId(purchaseSeat.getProgramId());
        seatVo.setTicketCategoryId(purchaseSeat.getTicketCategoryId());
        seatVo.setRowCode(purchaseSeat.getRowCode());
        seatVo.setColCode(purchaseSeat.getColCode());
        seatVo.setSeatType(purchaseSeat.getSeatType());
        seatVo.setSeatTypeName(purchaseSeat.getSeatTypeName());
        seatVo.setPrice(purchaseSeat.getPrice());
        seatVo.setSellStatus(purchaseSeat.getSellStatus());
        seatVo.setTicketUserId(purchaseSeat.getTicketUserId());
        return seatVo;
    }
}