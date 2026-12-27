package com.ticketflow.program.service.order;

import com.ticketflow.program.service.program.ProgramService;

import com.alibaba.fastjson.JSON;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.contract.domain.PendingOrder;
import com.ticketflow.program.domain.PurchaseSeat;
import com.ticketflow.contract.dto.OrderTicketUserCreateDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.program.messaging.outbound.CreateOrderSend;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.util.DateUtils;
import com.ticketflow.program.vo.ProgramVo;
import com.ticketflow.contract.vo.SeatVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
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
public class OrderMqService {

    /**
     * 等 Kafka ack 的上限。
     * <p>
     * 这个值直接决定下单接口的延迟下限：压测实测 500ms 时，p95 被钉在 ~480ms，
     * 且网关并发闸（200）算下来有效吞吐只有 ~416 rps。
     * <p>
     * 但压测实测：把它降到 100ms 并不会稳定提升吞吐（250 rps 的 p95 在 13~70ms 间摆动），
     * 反而让「超时降级」的比例上升，把 PENDING 队列灌爆（一次 5 分钟压测写出 3.9 万条，
     * 而对账每分钟只清 200 条）。所以默认值保持 500ms，只把它变成可配置项，
     * 需要时按环境调——真正该修的是下面 max.block.ms 的 60 秒阻塞。
     */
    @Value("${ticketflow.order.kafka-ack-await-ms:500}")
    private long kafkaSendAwaitMs;
    private static final String DEFAULT_PROGRAM_PICTURE =
            "https://ticketflow.com/pic/default.jpg";

    private final CreateOrderSend createOrderSend;
    private final ProgramService programService;
    private final RedisCache redisCache;
    private final OrderCompensationService compensationService;

    /**
     * 把 Lua 扣减成功后拿到的座位快照组装成 Kafka 建单消息。
     * <p>
     * 只读本地缓存（{@code getProgramAndShowLocalOnly}）：此处已在锁外、库存已扣减，
     * 不允许再回源拖长临界路径；缓存缺失直接抛异常，由调用方回滚已扣减的 Redis 资源。
     * 订单金额按座位价格汇总，座位描述在这里统一格式化为"N排N列"。
     * @throws TicketFlowFrameException 座位列表为空（{@code SEAT_NOT_EXIST}）
     */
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

    /**
     * 投递建单消息到 Kafka 并等待发送结果（受 {@code kafkaSendAwaitMs} 限制）。
     * <p>
     * 发送成功返回订单号；明确失败且座位仍归属本单时即时回滚 Redis 座位/限购并抛异常；
     * 等待超时/中断时降级为已受理，写入 PENDING 交由对账任务裁决。
     *
     * @param orderCreateMq    建单消息
     * @param purchaseSeatList 已锁定座位（用于失败回滚）
     * @return 订单号字符串
     */
    public String createOrderByMq(OrderCreateMq orderCreateMq, List<PurchaseSeat> purchaseSeatList) {
        final String orderNumber = String.valueOf(orderCreateMq.getOrderNumber());
        try {
            redisCache.increment(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_ACCEPTED_SEQ,
                    orderCreateMq.getProgramId()), 1L);
        } catch (Exception e) {
            log.debug("累加已受理水位失败 orderNumber : {}", orderNumber, e);
        }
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
            // 明确发送失败并已即时回滚：该订单不会落库，计入已落库水位，避免在途水位永久虚高
            try {
                redisCache.increment(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_PERSISTED_SEQ,
                        orderCreateMq.getProgramId()), 1L);
            } catch (Exception e) {
                log.debug("累加已落库水位失败 orderNumber : {}", orderNumber, e);
            }
            sendFailureRef.set(new TicketFlowFrameException(ex));
            latch.countDown();
        });
        try {
            if (!latch.await(kafkaSendAwaitMs, TimeUnit.MILLISECONDS)) {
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

    /**
     * 将发送超时的订单写入该节目的 PENDING 列表（保留 7 天）并标记节目待对账。
     *
     * @param orderCreateMq 建单消息
     */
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
