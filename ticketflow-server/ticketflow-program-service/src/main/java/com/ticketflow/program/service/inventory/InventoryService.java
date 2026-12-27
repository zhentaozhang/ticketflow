package com.ticketflow.program.service.inventory;

import cn.hutool.core.collection.CollectionUtil;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.dto.ProgramOperateDataDto;
import com.ticketflow.contract.dto.ReduceRemainNumberDto;
import com.ticketflow.contract.dto.SeatSellStatusDto;
import com.ticketflow.contract.dto.TicketCategoryCountDto;
import com.ticketflow.program.entity.OrderLockRecord;
import com.ticketflow.program.entity.Seat;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.OrderVersion;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.program.mapper.OrderLockRecordMapper;
import com.ticketflow.program.mapper.SeatMapper;
import com.ticketflow.program.mapper.TicketCategoryMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.repeatlimit.annotation.RepeatLimit;
import com.ticketflow.program.enums.OrderLockStatus;
import com.ticketflow.util.DateUtils;
import com.ticketflow.contract.vo.SeatSellStatusVo;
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

import static com.ticketflow.constant.RepeatLimitBizNames.PAY_OR_CANCEL_PROGRAM_ORDER;

/**
 * 节目库存与座位状态迁移。
 * <p>
 * 锁座/扣余票、支付/取消/退款回迁全部在本地事务内完成；Redis 只作为跨服务信号，
 * 统一在事务提交后写入，避免 DB 回滚后留下“已锁座”的假信号。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryService {

    private static final int SEAT_OWNER_EXPIRE_SECONDS = 1800;
    /** Redis 锁座凭据 10 分钟过期，过期后 PENDING 裁决回落到 DB 订单存在性检查。 */
    private static final int LOCK_RECORD_EXPIRE_MINUTES = 10;

    private final SeatMapper seatMapper;
    private final TicketCategoryMapper ticketCategoryMapper;
    private final OrderLockRecordMapper orderLockRecordMapper;
    private final RedisCache redisCache;

    /**
     * 锁座并扣减票档余票（订单服务建单前同步预扣，本地事务内完成）。
     * <p>
     * 按订单锁座记录幂等：LOCKED 直接返回成功、RELEASED 重新执行锁座、SOLD 抛状态冲突。
     * 要求座位全部存在且均为未售，CAS 更新座位为锁定并写入锁座订单号，扣减对应票档余票；
     * 提交后写入 Redis 锁座凭据。
     *
     * @param reduceRemainNumberDto 订单号、节目、座位与票档数量
     * @return true 表示锁座与扣减成功
     * @throws TicketFlowFrameException 座位不存在/数量不符/非未售，或锁座状态冲突
     */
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
        }
        return true;
    }

    /**
     * 支付 / 取消 / 退款后回写节目侧座位状态与余票（本地事务内完成）。
     * <p>
     * 只支持 V2（{@code orderVersion=V2}）；目标状态只接受 SOLD / NO_SOLD。
     * 幂等分支排在归属校验之前：锁座记录已是终态或座位已是目标状态时直接返回成功；
     * 其余情况校验座位归属本单后迁移座位状态、增减余票并更新锁座记录状态。
     *
     * @param programOperateDataDto 节目、订单、目标售卖状态与座位列表
     * @return true 表示已收敛到目标状态
     * @throws TicketFlowFrameException 参数非法、订单版本不支持、归属不匹配或状态冲突
     */
    @RepeatLimit(name = PAY_OR_CANCEL_PROGRAM_ORDER,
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
        // 只支持 V2：非 V2（含 orderVersion 为空/传错）一律显式拒绝，
        // 不能分流到不查锁座凭据、不校验 owner 的简化分支，否则"版本对不上"会变成"用另一套语义操作座位"。
        if (!OrderVersion.V2_VERSION.getValue().equals(orderVersion)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_LOCK_STATE_CONFLICT);
        }
        OrderLockRecord lockRecord = orderNumber != null
                ? findOrderLockRecord(programOperateDataDto.getProgramId(), orderNumber)
                : null;
        boolean refunding = false;
        if (lockRecord != null) {
            int lockStatus = lockRecord.getLockStatus() == null
                    ? OrderLockStatus.LOCKED.getCode() : lockRecord.getLockStatus();
            // 幂等分支必须排在归属校验之前：这两条是"这笔订单的这个动作已经生效过"的终态判断，
            // 迟到的重复消息（outbox 重试、Kafka 重投、延迟队列补发）理应幂等成功。
            // 若先做 assertSeatOwnerMatches，座位被新订单重新锁定后 owner 不再是本单，
            // 这条本应幂等成功的重复取消会抛 ORDER_LOCK_STATE_CONFLICT，被当成可重试错误，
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
        } else if (orderNumber != null) {
            log.warn("节目数据操作缺少订单锁座记录，继续按座位当前状态收敛 programId : {} orderNumber : {} targetSellStatus : {}",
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

        // 没有锁座凭据时，只能靠 orderStatus 判方向；orderStatus 缺失才退回按座位当前状态推断。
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
                    throw new TicketFlowFrameException(BaseCode.SEAT_STATUS_NOT_ALLOWED);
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
                // 兼容没有 lock_order_number 的存量在途座位；有归属时必须仍是本单。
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
        updateOrderLockRecordStatus(lockRecord, targetSellStatus);
        return true;
    }

    /**
     * 查询指定座位当前的售卖状态（订单服务对账用）；入参为空或座位不存在时返回空列表。
     *
     * @param seatSellStatusDto 节目 id 与座位 id 列表
     * @return 座位 id 与售卖状态
     */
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
     * 只允许当前订单操作自己仍持有的座位；存量数据归属可能为 NULL，继续兼容。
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
     * 存量数据归属可能为 NULL，保留 NULL 兼容分支；成功后清空归属。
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
        // 事务提交后再写 Redis 凭据，避免 DB 回滚留下假锁座信号
        runAfterCommit(() -> {
            try {
                redisCache.set(lockRecordKey, "1", LOCK_RECORD_EXPIRE_MINUTES, TimeUnit.MINUTES);
            } catch (Exception e) {
                log.error("锁座成功后写 Redis 凭据失败，PENDING 裁决将回落到订单存在性检查 "
                        + "programId : {} orderNumber : {}", programId, orderNumber, e);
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