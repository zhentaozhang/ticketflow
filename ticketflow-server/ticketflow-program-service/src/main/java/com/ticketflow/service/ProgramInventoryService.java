package com.ticketflow.service;

import cn.hutool.core.collection.CollectionUtil;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.ProgramOperateDataDto;
import com.ticketflow.dto.ReduceRemainNumberDto;
import com.ticketflow.dto.SeatSellStatusDto;
import com.ticketflow.dto.TicketCategoryCountDto;
import com.ticketflow.entity.OrderLockRecord;
import com.ticketflow.entity.Seat;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.OrderLockRecordMapper;
import com.ticketflow.mapper.SeatMapper;
import com.ticketflow.mapper.TicketCategoryMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.repeatexecutelimit.annotion.RepeatExecuteLimit;
import com.ticketflow.service.enums.OrderLockStatus;
import com.ticketflow.util.DateUtils;
import com.ticketflow.vo.SeatSellStatusVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.ticketflow.core.RepeatExecuteLimitConstants.PAY_OR_CANCEL_PROGRAM_ORDER;

/**
 * 节目库存与座位状态迁移。
 * <p>
 * 锁座/扣余票、支付/取消/退款回迁全部在本地事务内完成；Redis 只作为跨服务信号，
 * 统一在事务提交后写入，避免 DB 回滚后留下“已锁座”的假信号。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProgramInventoryService {

    private static final int SEAT_OWNER_EXPIRE_SECONDS = 1800;
    private static final int LOCK_RECORD_EXPIRE_MINUTES = 10;

    private final SeatMapper seatMapper;
    private final TicketCategoryMapper ticketCategoryMapper;
    private final OrderLockRecordMapper orderLockRecordMapper;
    private final RedisCache redisCache;

    @Transactional(rollbackFor = Exception.class)
    public Boolean operateSeatLockAndTicketCategoryRemainNumber(ReduceRemainNumberDto reduceRemainNumberDto) {
        List<TicketCategoryCountDto> ticketCategoryCountDtoList =
                reduceRemainNumberDto.getTicketCategoryCountDtoList();
        List<Long> seatIdList = reduceRemainNumberDto.getSeatIdList();
        if (CollectionUtil.isEmpty(seatIdList)) {
            throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
        }

        Long orderNumber = reduceRemainNumberDto.getOrderNumber();
        // 幂等核验看状态：LOCKED 幂等返回，RELEASED 重新锁，SOLD 冲突。
        OrderLockRecord existingLockRecord = findOrderLockRecord(
                reduceRemainNumberDto.getProgramId(), orderNumber);
        if (existingLockRecord != null) {
            Integer lockStatus = existingLockRecord.getLockStatus();
            if (Objects.equals(lockStatus, OrderLockStatus.LOCKED.getCode())) {
                log.info("检测到订单锁定重试请求，DB 凭据为 LOCKED，直接幂等返回成功 orderNumber: {}", orderNumber);
                writeLockRecordRedisAfterCommit(reduceRemainNumberDto.getProgramId(), orderNumber);
                writeSeatOwnerAfterCommit(reduceRemainNumberDto.getProgramId(), orderNumber, seatIdList);
                return Boolean.TRUE;
            }
            if (Objects.equals(lockStatus, OrderLockStatus.SOLD.getCode())) {
                throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
            }
            log.info("订单锁座记录为 RELEASED，重新执行锁座 orderNumber: {}", orderNumber);
        }

        List<Seat> seatList = seatMapper.selectList(Wrappers.lambdaQuery(Seat.class)
                .eq(Seat::getProgramId, reduceRemainNumberDto.getProgramId())
                .in(Seat::getId, seatIdList));
        if (CollectionUtil.isEmpty(seatList)) {
            throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
        }
        if (seatList.size() != seatIdList.size()) {
            throw new TicketFlowFrameException(BaseCode.SEAT_UPDATE_REL_COUNT_NOT_EQUAL_PRESET_COUNT);
        }
        for (Seat seat : seatList) {
            if (!Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode())) {
                throw new TicketFlowFrameException(BaseCode.SEAT_IS_NOT_NOT_SOLD);
            }
        }

        Seat updateSeat = new Seat();
        updateSeat.setSellStatus(reduceRemainNumberDto.getSellStatus());
        if (orderNumber != null) {
            updateSeat.setLockOrderNumber(orderNumber);
        }
        int lockedRows = seatMapper.update(updateSeat, Wrappers.lambdaUpdate(Seat.class)
                .eq(Seat::getProgramId, reduceRemainNumberDto.getProgramId())
                .eq(Seat::getSellStatus, SellStatus.NO_SOLD.getCode())
                .in(Seat::getId, seatIdList));
        if (lockedRows != seatIdList.size()) {
            throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
        }

        int updateRemainNumberCount = 0;
        for (TicketCategoryCountDto ticketCategoryCountDto : ticketCategoryCountDtoList) {
            updateRemainNumberCount += ticketCategoryMapper.reduceRemainNumber(
                    ticketCategoryCountDto.getCount(),
                    ticketCategoryCountDto.getTicketCategoryId(),
                    reduceRemainNumberDto.getProgramId());
        }
        if (updateRemainNumberCount != ticketCategoryCountDtoList.size()) {
            throw new TicketFlowFrameException(BaseCode.UPDATE_TICKET_CATEGORY_COUNT_NOT_CORRECT);
        }
        if (orderNumber != null) {
            if (existingLockRecord == null) {
                OrderLockRecord lockRecord = new OrderLockRecord();
                lockRecord.setOrderNumber(orderNumber);
                lockRecord.setProgramId(reduceRemainNumberDto.getProgramId());
                lockRecord.setLockStatus(OrderLockStatus.LOCKED.getCode());
                orderLockRecordMapper.insert(lockRecord);
            } else {
                orderLockRecordMapper.update(null, Wrappers.lambdaUpdate(OrderLockRecord.class)
                        .eq(OrderLockRecord::getProgramId, reduceRemainNumberDto.getProgramId())
                        .eq(OrderLockRecord::getOrderNumber, orderNumber)
                        .set(OrderLockRecord::getLockStatus, OrderLockStatus.LOCKED.getCode())
                        .set(OrderLockRecord::getEditTime, DateUtils.now()));
            }
            writeLockRecordRedisAfterCommit(reduceRemainNumberDto.getProgramId(), orderNumber);
            writeSeatOwnerAfterCommit(reduceRemainNumberDto.getProgramId(), orderNumber, seatIdList);
        }
        return true;
    }

    @RepeatExecuteLimit(name = PAY_OR_CANCEL_PROGRAM_ORDER,
            keys = {"#programOperateDataDto.programId", "#programOperateDataDto.orderNumber",
                    "#programOperateDataDto.sellStatus", "#programOperateDataDto.seatIdList"},
            durationTime = 10)
    @Transactional(rollbackFor = Exception.class)
    public Boolean operateProgramData(ProgramOperateDataDto programOperateDataDto) {
        List<Long> seatIdList = programOperateDataDto.getSeatIdList();
        if (CollectionUtil.isEmpty(seatIdList)) {
            throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
        }
        List<Seat> seatList = seatMapper.selectList(Wrappers.lambdaQuery(Seat.class)
                .eq(Seat::getProgramId, programOperateDataDto.getProgramId())
                .in(Seat::getId, seatIdList));
        if (CollectionUtil.isEmpty(seatList)) {
            throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
        }
        if (seatList.size() != seatIdList.size()) {
            throw new TicketFlowFrameException(BaseCode.SEAT_UPDATE_REL_COUNT_NOT_EQUAL_PRESET_COUNT);
        }
        if (!Objects.equals(programOperateDataDto.getSellStatus(), SellStatus.SOLD.getCode())
                && !Objects.equals(programOperateDataDto.getSellStatus(), SellStatus.NO_SOLD.getCode())) {
            throw new TicketFlowFrameException(BaseCode.SEAT_OPERATE_IS_NOT_NOT_SOLD_OR_SOLD);
        }

        Integer orderVersion = programOperateDataDto.getOrderVersion();
        Integer targetSellStatus = programOperateDataDto.getSellStatus();
        Long orderNumber = programOperateDataDto.getOrderNumber();
        Integer operateStatusCode = programOperateDataDto.getOperateStatus();
        OrderStatus operateStatus = operateStatusCode == null ? null : OrderStatus.getRc(operateStatusCode);
        boolean targetSold = Objects.equals(targetSellStatus, SellStatus.SOLD.getCode());
        if (operateStatusCode != null && operateStatus == null) {
            throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
        }
        if (operateStatus != null) {
            if (targetSold && !Objects.equals(operateStatus, OrderStatus.PAY)) {
                throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
            }
            if (!targetSold && Objects.equals(operateStatus, OrderStatus.PAY)) {
                throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
            }
        }
        boolean v2Order = ProgramOrderVersion.V2_VERSION.getValue().equals(orderVersion);
        OrderLockRecord lockRecord = v2Order && orderNumber != null
                ? findOrderLockRecord(programOperateDataDto.getProgramId(), orderNumber)
                : null;
        boolean refunding = false;
        if (lockRecord != null) {
            int lockStatus = lockRecord.getLockStatus() == null
                    ? OrderLockStatus.LOCKED.getCode() : lockRecord.getLockStatus();
            // 幂等分支必须排在归属校验之前：这两条是"这笔订单的这个动作已经生效过"的终态判断，
            // 迟到的重复消息（outbox 重试、Kafka 重投、延迟队列补发）理应幂等成功。
            // 以前把 assertSeatOwnerMatches 放在前面，座位一旦被新订单重新锁定，owner 就不再是本单，
            // 于是这条本应幂等成功的重复取消会抛 ORDER_LOCK_STATE_CONFLICT，被当成可重试错误，
            // outbox 重试 6 次后进死信——每次重试都在重复同一个必然失败的动作。
            if (targetSold && lockStatus == OrderLockStatus.SOLD.getCode()) {
                return true;
            }
            if (!targetSold && lockStatus == OrderLockStatus.RELEASED.getCode()) {
                return true;
            }
            if (targetSold && lockStatus != OrderLockStatus.LOCKED.getCode()) {
                throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
            }
            boolean inferredRefund = lockStatus == OrderLockStatus.SOLD.getCode()
                    || seatList.stream().anyMatch(seat ->
                    Objects.equals(seat.getSellStatus(), SellStatus.SOLD.getCode()));
            refunding = !targetSold && (Objects.equals(operateStatus, OrderStatus.REFUND)
                    || (operateStatus == null && inferredRefund));
        } else if (!targetSold && Objects.equals(operateStatus, OrderStatus.REFUND)) {
            refunding = true;
        } else if (v2Order && orderNumber != null) {
            log.warn("节目数据操作缺少订单锁座记录，按历史数据继续 programId : {} orderNumber : {} targetSellStatus : {}",
                    programOperateDataDto.getProgramId(), orderNumber, targetSellStatus);
        }

        boolean allTarget = seatList.stream()
                .allMatch(seat -> Objects.equals(seat.getSellStatus(), targetSellStatus));
        if (allTarget) {
            log.info("operateProgramData 座位已全部处于目标状态，触发幂等返回成功 programId : {} "
                            + "orderVersion : {} targetSellStatus : {} seatIdList : {}",
                    programOperateDataDto.getProgramId(), orderVersion, targetSellStatus, seatIdList);
            updateOrderLockRecordStatus(lockRecord, targetSellStatus);
            return true;
        }

        // 座位归属是支付/取消/退款的第一道闸：订单号不匹配说明该座位已经被新订单占用，
        // 迟到的旧消息不能把它改成 SOLD，也不能释放新订单的锁。
        // 位置刻意排在两个幂等分支（锁座记录已是终态 / 座位已是目标状态）之后：
        // 已经生效过的重复消息必须幂等成功，不能被归属校验拦成冲突。
        assertSeatOwnerMatches(seatList, orderNumber);

        if (!ProgramOrderVersion.V2_VERSION.getValue().equals(orderVersion)) {
            boolean toSold = Objects.equals(programOperateDataDto.getSellStatus(), SellStatus.SOLD.getCode());
            for (Seat seat : seatList) {
                if (toSold && Objects.equals(seat.getSellStatus(), SellStatus.SOLD.getCode())) {
                    throw new TicketFlowFrameException(BaseCode.SEAT_SOLD);
                }
            }
            Seat updateSeat = new Seat();
            updateSeat.setSellStatus(toSold ? SellStatus.SOLD.getCode() : SellStatus.NO_SOLD.getCode());
            if (toSold) {
                updateSeat.setLockOrderNumber(orderNumber);
                seatMapper.update(updateSeat, Wrappers.lambdaUpdate(Seat.class)
                        .eq(Seat::getProgramId, programOperateDataDto.getProgramId())
                        .in(Seat::getId, seatIdList));
            } else {
                releaseSeatsWithOwnerCas(programOperateDataDto.getProgramId(), seatList, orderNumber);
            }
            if (toSold) {
                for (TicketCategoryCountDto ticketCategoryCountDto
                        : programOperateDataDto.getTicketCategoryCountDtoList()) {
                    int affected = ticketCategoryMapper.reduceRemainNumber(
                            ticketCategoryCountDto.getCount(),
                            ticketCategoryCountDto.getTicketCategoryId(),
                            programOperateDataDto.getProgramId());
                    if (affected <= 0) {
                        throw new TicketFlowFrameException(BaseCode.UPDATE_TICKET_CATEGORY_COUNT_NOT_CORRECT);
                    }
                }
            } else {
                restoreRemainNumber(programOperateDataDto, seatList);
            }
        } else {
            if (!targetSold && lockRecord == null) {
                refunding = Objects.equals(operateStatus, OrderStatus.REFUND)
                        || (operateStatus == null && seatList.stream()
                        .anyMatch(seat -> Objects.equals(seat.getSellStatus(), SellStatus.SOLD.getCode())));
            }
            for (Seat seat : seatList) {
                if (targetSold) {
                    if (!Objects.equals(seat.getSellStatus(), SellStatus.LOCK.getCode())) {
                        throw new TicketFlowFrameException(BaseCode.SEAT_IS_NOT_NOT_LOCK);
                    }
                    continue;
                }
                if (refunding) {
                    if (!Objects.equals(seat.getSellStatus(), SellStatus.LOCK.getCode())
                            && !Objects.equals(seat.getSellStatus(), SellStatus.SOLD.getCode())
                            && !Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode())) {
                        throw new TicketFlowFrameException(
                                BaseCode.SEAT_OPERATE_IS_NOT_NOT_SOLD_OR_SOLD);
                    }
                } else if (!Objects.equals(seat.getSellStatus(), SellStatus.LOCK.getCode())
                        && !Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode())) {
                    throw new TicketFlowFrameException(BaseCode.SEAT_IS_NOT_NOT_LOCK);
                }
            }

            Seat updateSeat = new Seat();
            if (targetSold) {
                updateSeat.setSellStatus(SellStatus.SOLD.getCode());
                updateSeat.setLockOrderNumber(orderNumber);
                LambdaUpdateWrapper<Seat> soldWrapper = Wrappers.lambdaUpdate(Seat.class)
                        .eq(Seat::getProgramId, programOperateDataDto.getProgramId())
                        .eq(Seat::getSellStatus, SellStatus.LOCK.getCode())
                        .in(Seat::getId, seatIdList);
                if (orderNumber != null) {
                    // 兼容上线前没有 lock_order_number 的在途座位；有归属时必须仍是本单。
                    soldWrapper.and(item -> item.eq(Seat::getLockOrderNumber, orderNumber)
                            .or().isNull(Seat::getLockOrderNumber));
                }
                int soldRows = seatMapper.update(updateSeat, soldWrapper);
                if (soldRows != seatIdList.size()) {
                    throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
                }
            } else if (Objects.equals(programOperateDataDto.getSellStatus(), SellStatus.NO_SOLD.getCode())) {
                releaseSeatsWithOwnerCas(programOperateDataDto.getProgramId(), seatList, orderNumber);
                restoreRemainNumber(programOperateDataDto, seatList);
            }
        }
        updateOrderLockRecordStatus(lockRecord, targetSellStatus);
        return true;
    }

    public List<SeatSellStatusVo> selectSeatSellStatus(SeatSellStatusDto seatSellStatusDto) {
        List<Long> seatIdList = seatSellStatusDto.getSeatIdList();
        if (CollectionUtil.isEmpty(seatIdList)) {
            return new ArrayList<>();
        }
        List<Seat> seatList = seatMapper.selectList(Wrappers.lambdaQuery(Seat.class)
                .eq(Seat::getProgramId, seatSellStatusDto.getProgramId())
                .in(Seat::getId, seatIdList));
        if (CollectionUtil.isEmpty(seatList)) {
            return new ArrayList<>();
        }
        List<SeatSellStatusVo> result = new ArrayList<>(seatList.size());
        for (Seat seat : seatList) {
            SeatSellStatusVo vo = new SeatSellStatusVo();
            vo.setSeatId(seat.getId());
            vo.setSellStatus(seat.getSellStatus());
            result.add(vo);
        }
        return result;
    }

    private void restoreRemainNumber(ProgramOperateDataDto programOperateDataDto, List<Seat> seatList) {
        Map<Long, Long> transitionCountMap = seatList.stream()
                .filter(seat -> !Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode()))
                .collect(Collectors.groupingBy(Seat::getTicketCategoryId, Collectors.counting()));
        for (TicketCategoryCountDto ticketCategoryCountDto
                : programOperateDataDto.getTicketCategoryCountDtoList()) {
            long transitionCount = transitionCountMap.getOrDefault(
                    ticketCategoryCountDto.getTicketCategoryId(), 0L);
            if (transitionCount <= 0) {
                continue;
            }
            int affected = ticketCategoryMapper.increaseRemainNumber(
                    transitionCount, ticketCategoryCountDto.getTicketCategoryId(),
                    programOperateDataDto.getProgramId());
            if (affected <= 0) {
                throw new TicketFlowFrameException(BaseCode.UPDATE_TICKET_CATEGORY_COUNT_NOT_CORRECT);
            }
        }
    }

    /**
     * 只允许当前订单操作自己仍持有的座位；历史存量 NULL 归属继续兼容。
     */
    private void assertSeatOwnerMatches(List<Seat> seatList, Long orderNumber) {
        if (orderNumber == null) {
            return;
        }
        boolean foreignOwner = seatList.stream()
                .map(Seat::getLockOrderNumber)
                .filter(Objects::nonNull)
                .anyMatch(owner -> !Objects.equals(owner, orderNumber));
        if (foreignOwner) {
            throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
        }
    }

    /**
     * 释放座位时按 lock_order_number 做 CAS，防止迟到的旧订单释放已被新订单锁定的座位。
     * 历史存量行为 NULL，保留 NULL 兼容分支；成功后清空归属。
     */
    private void releaseSeatsWithOwnerCas(Long programId, List<Seat> seatList, Long orderNumber) {
        List<Long> transitionSeatIds = seatList.stream()
                .filter(seat -> !Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode()))
                .map(Seat::getId)
                .toList();
        if (transitionSeatIds.isEmpty()) {
            return;
        }
        Seat updateSeat = new Seat();
        updateSeat.setSellStatus(SellStatus.NO_SOLD.getCode());
        LambdaUpdateWrapper<Seat> wrapper = Wrappers.lambdaUpdate(Seat.class)
                .eq(Seat::getProgramId, programId)
                .in(Seat::getId, transitionSeatIds)
                .set(Seat::getLockOrderNumber, null);
        if (orderNumber != null) {
            wrapper.and(item -> item.eq(Seat::getLockOrderNumber, orderNumber)
                    .or().isNull(Seat::getLockOrderNumber));
        } else {
            wrapper.isNull(Seat::getLockOrderNumber);
        }
        int releasedRows = seatMapper.update(updateSeat, wrapper);
        if (releasedRows != transitionSeatIds.size()) {
            throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
        }
    }

    private void updateOrderLockRecordStatus(OrderLockRecord lockRecord, Integer targetSellStatus) {
        if (lockRecord == null || lockRecord.getId() == null) {
            return;
        }
        int targetLockStatus = Objects.equals(targetSellStatus, SellStatus.SOLD.getCode())
                ? OrderLockStatus.SOLD.getCode() : OrderLockStatus.RELEASED.getCode();
        orderLockRecordMapper.update(null, Wrappers.lambdaUpdate(OrderLockRecord.class)
                .eq(OrderLockRecord::getProgramId, lockRecord.getProgramId())
                .eq(OrderLockRecord::getOrderNumber, lockRecord.getOrderNumber())
                .set(OrderLockRecord::getLockStatus, targetLockStatus)
                .set(OrderLockRecord::getEditTime, DateUtils.now()));
    }

    private OrderLockRecord findOrderLockRecord(Long programId, Long orderNumber) {
        if (programId == null || orderNumber == null) {
            return null;
        }
        return orderLockRecordMapper.selectOne(Wrappers.lambdaQuery(OrderLockRecord.class)
                .eq(OrderLockRecord::getProgramId, programId)
                .eq(OrderLockRecord::getOrderNumber, orderNumber));
    }

    private void writeLockRecordRedisAfterCommit(Long programId, Long orderNumber) {
        RedisKeyBuild lockRecordKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_ORDER_LOCK_RECORD, programId, orderNumber);
        runAfterCommit(() -> {
            try {
                redisCache.set(lockRecordKey, "1", LOCK_RECORD_EXPIRE_MINUTES, TimeUnit.MINUTES);
            } catch (Exception e) {
                log.error("锁座成功后写 Redis 凭据失败，PENDING 裁决将回落到订单存在性检查 "
                        + "programId : {} orderNumber : {}", programId, orderNumber, e);
            }
        });
    }

    /**
     * 写座位归属（owner hash）。
     * <p>
     * TTL 只许补、不许改：owner hash 是节目级共享结构，一个节目的所有订单共用一张表。
     * 以前每次锁座都无条件 EXPIRE 1800，等于每来一单就把整场演出的归属信息寿命重置成 30 分钟；
     * 30 分钟后 owner 全部消失，之后任何取消/回滚/孤儿回收的 owner 校验都会失败，
     * Redis 锁座再也释放不掉（压测里表现为关单后上千个锁座不收敛）。
     * 正确做法：key 没有 TTL 时才补一次，已有 TTL（无论长短）一律不动。
     */
    private void writeSeatOwnerAfterCommit(Long programId, Long orderNumber, List<Long> seatIdList) {
        if (CollectionUtil.isEmpty(seatIdList)) {
            return;
        }
        runAfterCommit(() -> {
            try {
                RedisKeyBuild ownerKey = RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER, programId);
                Map<String, String> owners = seatIdList.stream()
                        .collect(Collectors.toMap(String::valueOf,
                                ignored -> String.valueOf(orderNumber), (left, right) -> right));
                // 单字段 putHash 是 HSET + EXPIRE 的原子脚本，会无条件刷新 TTL；批量版同样会带 TTL。
                // 所以先看现有 TTL 再决定走哪条：
                //   - key 不存在或无 TTL（-2 / -1）：用带 TTL 的批量写，一次脚本内完成 HSET+EXPIRE；
                //   - key 已有 TTL：用不带 TTL 的批量写，绝不延长（否则每来一单都把整场演出的
                //     归属信息寿命重置成 30 分钟，30 分钟后 owner 全部消失、锁座再也释放不掉）。
                if (redisCache.ttlSeconds(ownerKey) < 0) {
                    redisCache.putHash(ownerKey, owners, SEAT_OWNER_EXPIRE_SECONDS, TimeUnit.SECONDS);
                } else {
                    redisCache.putHash(ownerKey, owners);
                }
            } catch (Exception e) {
                log.error("锁座成功后写 Redis 座位归属失败 programId : {} orderNumber : {}",
                        programId, orderNumber, e);
            }
        });
    }

    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}