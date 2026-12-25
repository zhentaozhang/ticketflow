package com.ticketflow.program.service.inventory;

import cn.hutool.core.collection.CollectionUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.domain.ProgramInventoryProjectionEvent;
import com.ticketflow.contract.dto.TicketCategoryCountDto;
import com.ticketflow.program.entity.OrderLockRecord;
import com.ticketflow.program.entity.Seat;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.program.mapper.OrderLockRecordMapper;
import com.ticketflow.program.mapper.SeatMapper;
import com.ticketflow.program.mapper.TicketCategoryMapper;
import com.ticketflow.program.service.enums.OrderLockStatus;
import com.ticketflow.util.DateUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 节目库存异步微批投影器（乱序墓碑状态机）。
 * <p>
 * d_order_lock_record.lock_status 是单调偏序格：
 * ABSENT → LOCKED(11) / RELEASED(12 墓碑)；
 * LOCKED(11) → SOLD(13) / RELEASED(12)；
 * SOLD(13) → RELEASED(12，仅 REFUND)。
 * 同批按 programId + ticketCategoryId 合并净余票增减，单条 SQL 更新票档。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProgramInventoryBatchProjector {

    private final SeatMapper seatMapper;
    private final TicketCategoryMapper ticketCategoryMapper;
    private final OrderLockRecordMapper orderLockRecordMapper;
    private final TransactionTemplate transactionTemplate;

    /**
     * 批量投影入口：按 programId 分组，每组一个本地事务。
     */
    public void projectBatch(List<ProgramInventoryProjectionEvent> events) {
        if (CollectionUtil.isEmpty(events)) {
            return;
        }
        Map<Long, List<ProgramInventoryProjectionEvent>> byProgram = events.stream()
                .filter(event -> Objects.nonNull(event)
                        && Objects.nonNull(event.getProgramId())
                        && Objects.nonNull(event.getOrderNumber())
                        && Objects.nonNull(event.getTargetLockStatus()))
                .collect(Collectors.groupingBy(ProgramInventoryProjectionEvent::getProgramId,
                        LinkedHashMap::new, Collectors.toList()));
        for (Map.Entry<Long, List<ProgramInventoryProjectionEvent>> entry : byProgram.entrySet()) {
            transactionTemplate.execute(status -> {
                projectProgram(entry.getKey(), entry.getValue());
                return null;
            });
        }
    }

    private void projectProgram(Long programId, List<ProgramInventoryProjectionEvent> events) {
        Map<Long, Long> remainDeltaByCategory = new HashMap<>();
        Map<Long, Integer> lockStatusByOrder = prefetchLockStatus(programId, events);
        for (ProgramInventoryProjectionEvent event : events) {
            applyEvent(programId, event, lockStatusByOrder, remainDeltaByCategory);
        }
        for (Map.Entry<Long, Long> entry : remainDeltaByCategory.entrySet()) {
            long delta = entry.getValue();
            if (delta == 0) {
                continue;
            }
            long required = delta < 0 ? -delta : 0;
            int affected = ticketCategoryMapper.applyRemainDelta(
                    programId, entry.getKey(), delta, required);
            if (affected <= 0) {
                throw new TicketFlowFrameException(BaseCode.UPDATE_TICKET_CATEGORY_COUNT_NOT_CORRECT);
            }
        }
    }

    private Map<Long, Integer> prefetchLockStatus(Long programId,
                                                  List<ProgramInventoryProjectionEvent> events) {
        Map<Long, Integer> lockStatusByOrder = new HashMap<>();
        java.util.Set<Long> orderNumbers = new java.util.HashSet<>();
        for (ProgramInventoryProjectionEvent event : events) {
            if (event.getOrderNumber() != null) {
                orderNumbers.add(event.getOrderNumber());
            }
        }
        if (orderNumbers.isEmpty()) {
            return lockStatusByOrder;
        }
        List<OrderLockRecord> existingRecords = orderLockRecordMapper.selectList(
                Wrappers.lambdaQuery(OrderLockRecord.class)
                        .eq(OrderLockRecord::getProgramId, programId)
                        .in(OrderLockRecord::getOrderNumber, orderNumbers));
        if (existingRecords != null) {
            for (OrderLockRecord record : existingRecords) {
                if (record != null && record.getOrderNumber() != null) {
                    lockStatusByOrder.put(record.getOrderNumber(), record.getLockStatus());
                }
            }
        }
        return lockStatusByOrder;
    }

    private void applyEvent(Long programId, ProgramInventoryProjectionEvent event,
                            Map<Long, Integer> lockStatusByOrder,
                            Map<Long, Long> remainDeltaByCategory) {
        Long orderNumber = event.getOrderNumber();
        Integer target = event.getTargetLockStatus();
        Integer current = lockStatusByOrder.get(orderNumber);
        List<Long> seatIds = event.getSeatIds();
        if (CollectionUtil.isEmpty(seatIds)) {
            return;
        }

        if (Objects.equals(target, ProgramInventoryProjectionEvent.LOCK_STATUS_LOCKED)) {
            applyLock(programId, orderNumber, seatIds, event.getCategoryCounts(), current,
                    lockStatusByOrder, remainDeltaByCategory);
        } else if (Objects.equals(target, ProgramInventoryProjectionEvent.LOCK_STATUS_RELEASED)) {
            applyRelease(programId, orderNumber, seatIds, event.getOperateOrderStatus(),
                    current, lockStatusByOrder, remainDeltaByCategory);
        } else if (Objects.equals(target, ProgramInventoryProjectionEvent.LOCK_STATUS_SOLD)) {
            applySold(programId, orderNumber, seatIds, current, lockStatusByOrder);
        }
    }

    private void applyLock(Long programId, Long orderNumber, List<Long> seatIds,
                           List<TicketCategoryCountDto> categoryCounts, Integer current,
                           Map<Long, Integer> lockStatusByOrder,
                           Map<Long, Long> remainDeltaByCategory) {
        if (current != null) {
            // LOCKED 重投 / RELEASED 墓碑 / SOLD 终态：幂等跳过
            return;
        }
        Seat updateSeat = new Seat();
        updateSeat.setSellStatus(SellStatus.LOCK.getCode());
        updateSeat.setLockOrderNumber(orderNumber);
        int lockedRows = seatMapper.update(updateSeat, Wrappers.lambdaUpdate(Seat.class)
                .eq(Seat::getProgramId, programId)
                .eq(Seat::getSellStatus, SellStatus.NO_SOLD.getCode())
                .in(Seat::getId, seatIds));
        if (lockedRows != seatIds.size()) {
            log.warn("库存投影锁座跳过：座位状态不匹配 programId : {} orderNumber : {} expected : {} actual : {}",
                    programId, orderNumber, seatIds.size(), lockedRows);
            return;
        }
        insertLockRecord(programId, orderNumber, OrderLockStatus.LOCKED, lockStatusByOrder);
        accumulateCategoryCounts(remainDeltaByCategory, categoryCounts, -1L);
    }

    private void applyRelease(Long programId, Long orderNumber, List<Long> seatIds,
                              Integer operateOrderStatus, Integer current,
                              Map<Long, Integer> lockStatusByOrder,
                              Map<Long, Long> remainDeltaByCategory) {
        if (current == null) {
            // 取消先于锁座到达：写 RELEASED 墓碑，不动座位与余票
            insertLockRecord(programId, orderNumber, OrderLockStatus.RELEASED, lockStatusByOrder);
            return;
        }
        if (Objects.equals(current, OrderLockStatus.RELEASED.getCode())) {
            return;
        }
        if (Objects.equals(current, OrderLockStatus.LOCKED.getCode())) {
            List<Seat> owned = seatMapper.selectList(Wrappers.lambdaQuery(Seat.class)
                    .eq(Seat::getProgramId, programId)
                    .eq(Seat::getLockOrderNumber, orderNumber)
                    .eq(Seat::getSellStatus, SellStatus.LOCK.getCode())
                    .in(Seat::getId, seatIds));
            releaseSeats(programId, orderNumber, owned, SellStatus.LOCK, remainDeltaByCategory);
            updateLockRecord(programId, orderNumber, OrderLockStatus.LOCKED, OrderLockStatus.RELEASED,
                    lockStatusByOrder);
            return;
        }
        if (Objects.equals(current, OrderLockStatus.SOLD.getCode())
                && Objects.equals(operateOrderStatus, OrderStatus.REFUND.getCode())) {
            List<Seat> owned = seatMapper.selectList(Wrappers.lambdaQuery(Seat.class)
                    .eq(Seat::getProgramId, programId)
                    .eq(Seat::getLockOrderNumber, orderNumber)
                    .eq(Seat::getSellStatus, SellStatus.SOLD.getCode())
                    .in(Seat::getId, seatIds));
            releaseSeats(programId, orderNumber, owned, SellStatus.SOLD, remainDeltaByCategory);
            updateLockRecord(programId, orderNumber, OrderLockStatus.SOLD, OrderLockStatus.RELEASED,
                    lockStatusByOrder);
        }
    }

    private void releaseSeats(Long programId, Long orderNumber, List<Seat> owned,
                              SellStatus expectedStatus, Map<Long, Long> remainDeltaByCategory) {
        if (CollectionUtil.isEmpty(owned)) {
            return;
        }
        List<Long> ownedIds = owned.stream().map(Seat::getId).toList();
        seatMapper.update(null, Wrappers.lambdaUpdate(Seat.class)
                .eq(Seat::getProgramId, programId)
                .in(Seat::getId, ownedIds)
                .eq(Seat::getLockOrderNumber, orderNumber)
                .eq(Seat::getSellStatus, expectedStatus.getCode())
                .set(Seat::getSellStatus, SellStatus.NO_SOLD.getCode())
                .set(Seat::getLockOrderNumber, null));
        Map<Long, Long> releasedByCategory = owned.stream()
                .filter(seat -> Objects.nonNull(seat.getTicketCategoryId()))
                .collect(Collectors.groupingBy(Seat::getTicketCategoryId, Collectors.counting()));
        releasedByCategory.forEach((categoryId, count) ->
                remainDeltaByCategory.merge(categoryId, count, Long::sum));
    }

    private void applySold(Long programId, Long orderNumber, List<Long> seatIds, Integer current,
                           Map<Long, Integer> lockStatusByOrder) {
        if (!Objects.equals(current, OrderLockStatus.LOCKED.getCode())) {
            return;
        }
        Seat updateSeat = new Seat();
        updateSeat.setSellStatus(SellStatus.SOLD.getCode());
        updateSeat.setLockOrderNumber(orderNumber);
        int soldRows = seatMapper.update(updateSeat, Wrappers.lambdaUpdate(Seat.class)
                .eq(Seat::getProgramId, programId)
                .eq(Seat::getLockOrderNumber, orderNumber)
                .eq(Seat::getSellStatus, SellStatus.LOCK.getCode())
                .in(Seat::getId, seatIds));
        if (soldRows == seatIds.size()) {
            updateLockRecord(programId, orderNumber, OrderLockStatus.LOCKED, OrderLockStatus.SOLD,
                    lockStatusByOrder);
        } else {
            log.warn("库存投影支付确认跳过：座位状态不匹配 programId : {} orderNumber : {} expected : {} actual : {}",
                    programId, orderNumber, seatIds.size(), soldRows);
        }
    }

    private void accumulateCategoryCounts(Map<Long, Long> remainDeltaByCategory,
                                          List<TicketCategoryCountDto> categoryCounts, long sign) {
        if (CollectionUtil.isEmpty(categoryCounts)) {
            return;
        }
        for (TicketCategoryCountDto countDto : categoryCounts) {
            if (Objects.isNull(countDto.getTicketCategoryId()) || Objects.isNull(countDto.getCount())) {
                continue;
            }
            remainDeltaByCategory.merge(countDto.getTicketCategoryId(),
                    sign * countDto.getCount(), Long::sum);
        }
    }

    private void insertLockRecord(Long programId, Long orderNumber, OrderLockStatus status,
                                  Map<Long, Integer> lockStatusByOrder) {
        OrderLockRecord record = new OrderLockRecord();
        record.setProgramId(programId);
        record.setOrderNumber(orderNumber);
        record.setLockStatus(status.getCode());
        orderLockRecordMapper.insert(record);
        lockStatusByOrder.put(orderNumber, status.getCode());
    }

    private void updateLockRecord(Long programId, Long orderNumber,
                                  OrderLockStatus expected, OrderLockStatus target,
                                  Map<Long, Integer> lockStatusByOrder) {
        orderLockRecordMapper.update(null, Wrappers.lambdaUpdate(OrderLockRecord.class)
                .eq(OrderLockRecord::getProgramId, programId)
                .eq(OrderLockRecord::getOrderNumber, orderNumber)
                .eq(OrderLockRecord::getLockStatus, expected.getCode())
                .set(OrderLockRecord::getLockStatus, target.getCode())
                .set(OrderLockRecord::getEditTime, DateUtils.now()));
        lockStatusByOrder.put(orderNumber, target.getCode());
    }
}
