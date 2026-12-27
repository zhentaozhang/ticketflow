package com.ticketflow.program.service.order;

import com.ticketflow.program.service.seat.AutoMatchSeatService;

import com.ticketflow.program.domain.PurchaseSeat;
import com.ticketflow.program.dto.DelayOrderCancelDto;
import com.ticketflow.program.dto.ProgramOrderCreateDto;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.program.messaging.outbound.DelayOrderCancelSend;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.program.domain.CreateOrderTemporaryData;
import com.ticketflow.contract.vo.SeatVo;
import com.ticketflow.contract.vo.TicketCategoryVo;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 订单创建编排 Facade。
 * <p>
 * 缓存预热、Lua 参数构造、Kafka 投递、失败补偿和对账记录分别由独立服务承担。
 * 本类只保留稳定入口与“锁外发送”步骤顺序，避免策略层依赖内部实现。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderCacheService cacheService;
    private final OrderMqService mqService;
    private final OrderCompensationService compensationService;
    private final OrderRecordService recordService;
    private final AutoMatchSeatService autoMatchSeatService;
    private final DelayOrderCancelSend delayOrderCancelSend;
    private final MeterRegistry meterRegistry;

    List<SeatVo> matchAdjacentSeatsInRowMap(Map<String, List<SeatVo>> rowSeatMap, int seatCount) {
        return autoMatchSeatService.matchAdjacentSeatsInRowMap(rowSeatMap, seatCount);
    }

    /**
     * 按下单参数解析本次涉及的票档；任一票档 id 不在该场次票档列表中抛 {@code TICKET_CATEGORY_NOT_EXIST}。
     *
     * @param dto      下单参数
     * @param showTime 演出时间（用于票档缓存有效期）
     * @return 票档列表
     */
    public List<TicketCategoryVo> getTicketCategoryList(ProgramOrderCreateDto dto, Date showTime) {
        return cacheService.getTicketCategoryList(dto, showTime);
    }

    /**
     * 确保下单所需缓存就绪：补齐涉及的票档缓存并预热用户/限购相关数据。
     *
     * @param dto 下单参数
     */
    public void ensureProgramCacheReady(ProgramOrderCreateDto dto) {
        cacheService.ensureProgramCacheReady(dto);
    }

    /**
     * 为下单准备缓存并构造 Lua 入参，返回本次下单的临时数据（流水标识与订单号）。
     *
     * @param dto 下单参数
     * @return 下单临时数据
     */
    public CreateOrderTemporaryData prepareProgramCacheForCreate(ProgramOrderCreateDto dto) {
        return cacheService.prepareProgramCacheForCreate(dto);
    }

    /**
     * 为下单准备缓存并构造 Lua 入参（可跳过缓存就绪探测）。
     *
     * @param dto                下单参数
     * @param cacheReadyVerified 调用方已确保票档缓存就绪时为 true
     * @return 下单临时数据
     */
    public CreateOrderTemporaryData prepareProgramCacheForCreate(ProgramOrderCreateDto dto,
                                                                  boolean cacheReadyVerified) {
        return cacheService.prepareProgramCacheForCreate(dto, cacheReadyVerified);
    }

    /**
     * 锁外发送段：Lua 扣减已完成，这里构建订单、写对账任务、发 Kafka、投递延迟取消。
     */
    public String createNewAsyncAfterLock(ProgramOrderCreateDto dto,
                                          CreateOrderTemporaryData temporaryData,
                                          Integer orderVersion) {
        List<SeatVo> purchaseSeats = temporaryData.getPurchaseSeatList().stream()
                .map(this::convertToSeatVo)
                .collect(Collectors.toList());
        OrderCreateMq orderCreateMq;
        try {
            orderCreateMq = mqService.buildCreateOrderParam(
                    dto.getProgramId(),
                    dto.getUserId(),
                    dto.getTicketUserIdList().size(),
                    purchaseSeats,
                    temporaryData.getOrderNumber(),
                    orderVersion);
        } catch (RuntimeException e) {
            compensationService.rollbackAfterPostDeductFailure(
                    dto, purchaseSeats, temporaryData.getOrderNumber(), e);
            throw e;
        }
        orderCreateMq.setIdentifierId(temporaryData.getIdentifierId());
        BusinessMetrics.increment(meterRegistry, Metrics.ORDER_ACCEPT_TOTAL,
                Metrics.VERSION, String.valueOf(orderVersion));
        // 先登记待对账任务再发 Kafka，投递后进程崩溃也能由对账兜底
        recordService.submit(orderCreateMq.getProgramId());

        String orderNumber = mqService.createOrderByMq(
                orderCreateMq, temporaryData.getPurchaseSeatList());
        // 建单消息已受理后再投递延迟取消，避免建单失败仍触发关单
        DelayOrderCancelDto delayOrderCancelDto = new DelayOrderCancelDto();
        delayOrderCancelDto.setProgramId(orderCreateMq.getProgramId());
        delayOrderCancelDto.setOrderNumber(orderCreateMq.getOrderNumber());
        delayOrderCancelSend.sendMessage(delayOrderCancelDto);
        return orderNumber;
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
