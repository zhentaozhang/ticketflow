package com.ticketflow.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.entity.Program;
import com.ticketflow.entity.Seat;
import com.ticketflow.entity.TicketCategory;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.ProgramMapper;
import com.ticketflow.mapper.SeatMapper;
import com.ticketflow.mapper.TicketCategoryMapper;
import com.ticketflow.toolkit.UidGenerator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

/**
 * 后台管理写入口（T3-3）：节目 / 票档 / 座位的增删改、上下架与库存重置。
 * <p>
 * 所有写操作完成后统一走 afterCommit 失效：
 * 元数据失效与库存失效分开；库存失效前必须确认没有锁定/已售座位，避免缓存重建复活在途库存。
 */
@Service
@RequiredArgsConstructor
public class ProgramAdminService {

    private final ProgramMapper programMapper;
    private final TicketCategoryMapper ticketCategoryMapper;
    private final SeatMapper seatMapper;
    private final ProgramService programService;
    private final UidGenerator uidGenerator;

    @Transactional(rollbackFor = Exception.class)
    public Program saveProgram(Program program) {
        if (Objects.isNull(program.getId())) {
            program.setId(uidGenerator.getUid());
        }
        if (Objects.isNull(program.getStatus())) {
            program.setStatus(1);
        }
        programMapper.insert(program);
        programService.evictProgramMetadataAfterCommit(program.getId());
        return program;
    }

    @Transactional(rollbackFor = Exception.class)
    public Program updateProgram(Program program) {
        requireId(program.getId());
        programMapper.updateById(program);
        programService.evictProgramMetadataAfterCommit(program.getId());
        return programMapper.selectById(program.getId());
    }

    /**
     * 上架/下架：只切 status 并失效缓存。已售订单不受影响，只是不再对外可见/可下单。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean publish(Long programId, boolean published) {
        requireId(programId);
        int rows = programMapper.update(null, Wrappers.lambdaUpdate(Program.class)
                .eq(Program::getId, programId)
                .set(Program::getStatus, published ? 1 : 0));
        if (rows <= 0) {
            throw new TicketFlowFrameException(BaseCode.PROGRAM_NOT_EXIST);
        }
        programService.evictProgramMetadataAfterCommit(programId);
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public TicketCategory saveTicketCategory(TicketCategory ticketCategory) {
        requireId(ticketCategory.getProgramId());
        if (Objects.isNull(ticketCategory.getId())) {
            ticketCategory.setId(uidGenerator.getUid());
        }
        if (Objects.isNull(ticketCategory.getRemainNumber())) {
            ticketCategory.setRemainNumber(ticketCategory.getTotalNumber());
        }
        ticketCategoryMapper.insert(ticketCategory);
        programService.evictProgramMetadataAfterCommit(ticketCategory.getProgramId());
        return ticketCategory;
    }

    @Transactional(rollbackFor = Exception.class)
    public TicketCategory updateTicketCategory(TicketCategory ticketCategory) {
        requireId(ticketCategory.getId());
        TicketCategory previous = ticketCategoryMapper.selectById(ticketCategory.getId());
        ticketCategoryMapper.updateById(ticketCategory);
        TicketCategory latest = ticketCategoryMapper.selectById(ticketCategory.getId());
        if (Objects.nonNull(latest)) {
            if (inventoryChanged(previous, latest)) {
                programService.assertNoLiveInventory(latest.getProgramId(), latest.getId());
                programService.evictProgramInventoryAfterCommit(latest.getProgramId());
            }
            programService.evictProgramMetadataAfterCommit(latest.getProgramId());
        }
        return latest;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean deleteTicketCategory(Long ticketCategoryId) {
        requireId(ticketCategoryId);
        TicketCategory ticketCategory = ticketCategoryMapper.selectById(ticketCategoryId);
        if (Objects.isNull(ticketCategory)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_CATEGORY_NOT_EXIST_V2);
        }
        programService.assertNoLiveInventory(ticketCategory.getProgramId(), ticketCategory.getId());
        ticketCategoryMapper.deleteById(ticketCategoryId);
        programService.evictProgramInventoryAfterCommit(ticketCategory.getProgramId());
        programService.evictProgramMetadataAfterCommit(ticketCategory.getProgramId());
        return true;
    }

    /**
     * 库存重置：把剩余数量恢复为总数量。只允许在节目下架后操作（由管理端流程保证），
     * 这里不再额外校验，避免与已支付订单的权益冲突由运营决策承担。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean resetTicketCategoryStock(Long ticketCategoryId) {
        requireId(ticketCategoryId);
        TicketCategory ticketCategory = ticketCategoryMapper.selectById(ticketCategoryId);
        if (Objects.isNull(ticketCategory)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_CATEGORY_NOT_EXIST_V2);
        }
        programService.assertNoLiveInventory(ticketCategory.getProgramId(), ticketCategory.getId());
        ticketCategoryMapper.update(null, Wrappers.lambdaUpdate(TicketCategory.class)
                .eq(TicketCategory::getId, ticketCategoryId)
                .set(TicketCategory::getRemainNumber, ticketCategory.getTotalNumber()));
        programService.evictProgramInventoryAfterCommit(ticketCategory.getProgramId());
        programService.evictProgramMetadataAfterCommit(ticketCategory.getProgramId());
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public int batchSaveSeats(Long programId, Long ticketCategoryId, List<Seat> seatList) {
        requireId(programId);
        requireId(ticketCategoryId);
        programService.assertNoLiveInventory(programId, ticketCategoryId);
        int inserted = 0;
        for (Seat seat : seatList) {
            seat.setProgramId(programId);
            seat.setTicketCategoryId(ticketCategoryId);
            if (Objects.isNull(seat.getSellStatus())) {
                seat.setSellStatus(SellStatus.NO_SOLD.getCode());
            }
            inserted += seatMapper.insert(seat);
        }
        programService.evictProgramInventoryAfterCommit(programId);
        programService.evictProgramMetadataAfterCommit(programId);
        return inserted;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean deleteSeat(Long seatId) {
        requireId(seatId);
        Seat seat = seatMapper.selectById(seatId);
        if (Objects.isNull(seat)) {
            throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
        }
        if (!Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode())) {
            throw new TicketFlowFrameException(BaseCode.SEAT_IS_NOT_NOT_SOLD);
        }
        programService.assertNoLiveInventory(seat.getProgramId(), seat.getTicketCategoryId());
        seatMapper.deleteById(seatId);
        programService.evictProgramInventoryAfterCommit(seat.getProgramId());
        programService.evictProgramMetadataAfterCommit(seat.getProgramId());
        return true;
    }

    /**
     * 座位状态重置：把一个票档下的座位全部恢复为未售。
     */
    @Transactional(rollbackFor = Exception.class)
    public int resetSeats(Long programId, Long ticketCategoryId) {
        requireId(programId);
        requireId(ticketCategoryId);
        programService.assertNoLiveInventory(programId, ticketCategoryId);
        int rows = seatMapper.update(null, Wrappers.lambdaUpdate(Seat.class)
                .eq(Seat::getProgramId, programId)
                .eq(Seat::getTicketCategoryId, ticketCategoryId)
                .set(Seat::getSellStatus, SellStatus.NO_SOLD.getCode()));
        programService.evictProgramInventoryAfterCommit(programId);
        programService.evictProgramMetadataAfterCommit(programId);
        return rows;
    }

    private boolean inventoryChanged(TicketCategory previous, TicketCategory latest) {
        if (previous == null || latest == null) {
            return true;
        }
        return !Objects.equals(previous.getPrice(), latest.getPrice())
                || !Objects.equals(previous.getTotalNumber(), latest.getTotalNumber())
                || !Objects.equals(previous.getRemainNumber(), latest.getRemainNumber());
    }

    private void requireId(Long id) {
        if (Objects.isNull(id)) {
            throw new TicketFlowFrameException(BaseCode.PARAMETERS_CANNOT_BE_EMPTY);
        }
    }
}
