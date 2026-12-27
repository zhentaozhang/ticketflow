package com.ticketflow.program.service.program;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.program.entity.Program;
import com.ticketflow.program.entity.Seat;
import com.ticketflow.program.entity.TicketCategory;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.program.mapper.ProgramMapper;
import com.ticketflow.program.mapper.SeatMapper;
import com.ticketflow.program.mapper.TicketCategoryMapper;
import com.ticketflow.redisson.handler.BloomFilterHandler;
import com.ticketflow.program.search.SearchIndexService;
import com.ticketflow.idgenerator.UidGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Objects;

/**
 * 后台管理写入口：节目 / 票档 / 座位的增删改、上下架与库存重置。
 * <p>
 * 所有写操作完成后统一走 afterCommit 失效：
 * 元数据失效与库存失效分开；库存失效前必须确认没有锁定/已售座位，避免缓存重建复活在途库存。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminService {

    private final ProgramMapper programMapper;
    private final TicketCategoryMapper ticketCategoryMapper;
    private final SeatMapper seatMapper;
    private final ProgramService programService;
    private final SearchIndexService searchIndexService;
    private final BloomFilterHandler bloomFilterHandler;
    private final UidGenerator uidGenerator;

    /**
     * 新增节目：补默认 id/status 后入库，提交后失效元数据缓存、写入布隆过滤器并同步 ES 索引。
     *
     * @param program 节目信息
     * @return 新增后的节目
     */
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
        // 新建节目必须同时登记到布隆过滤器与 ES：
        // 布隆过滤器只在启动时「count()==0 才全量加载」，之后永远跳过重建，
        // 所以新 id 不主动 add 就永远不会被认作合法节目——详情页第一跳就 404（PROGRAM_NOT_EXIST），
        // 且重启也修不回来（过滤器非空 → 跳过重建）。
        runAfterCommit(() -> {
            addToBloomFilter(program.getId());
            searchIndexService.indexProgram(program.getId());
        });
        return program;
    }

    /**
     * 更新节目：按 id 更新，提交后失效元数据缓存、补布隆过滤器并刷新 ES 文档。
     *
     * @param program 节目信息（id 必填）
     * @return 更新后的节目
     */
    @Transactional(rollbackFor = Exception.class)
    public Program updateProgram(Program program) {
        requireId(program.getId());
        programMapper.updateById(program);
        programService.evictProgramMetadataAfterCommit(program.getId());
        // 标题/艺人/价格区间等字段都可能变，ES 文档要跟着刷新，否则搜索页展示旧数据。
        runAfterCommit(() -> {
            addToBloomFilter(program.getId());
            searchIndexService.indexProgram(program.getId());
        });
        return programMapper.selectById(program.getId());
    }

    /**
     * 上架/下架：只切 status 并失效缓存。已售订单不受影响，只是不再对外可见/可下单。
     * @throws TicketFlowFrameException 节目不存在（{@code PROGRAM_NOT_EXIST}）
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean publish(Long programId, boolean published) {
        requireId(programId);
        // 上下架必须同时写 programStatus：搜索索引的判据是 programStatus（isOnSale），
        // 只写 status（逻辑删除列）会让下架节目继续留在索引里——"下架了却还能搜到/点进去"。
        int rows = programMapper.update(null, Wrappers.lambdaUpdate(Program.class)
                .eq(Program::getId, programId)
                .set(Program::getStatus, published ? 1 : 0)
                .set(Program::getProgramStatus, published ? 1 : 0));
        if (rows <= 0) {
            throw new TicketFlowFrameException(BaseCode.PROGRAM_NOT_EXIST);
        }
        programService.evictProgramMetadataAfterCommit(programId);
        // 下架要把文档从索引里摘掉（indexProgram 内部按 programStatus 判断是 upsert 还是 delete）。
        runAfterCommit(() -> searchIndexService.indexProgram(programId));
        return true;
    }

    /**
     * 新增票档：{@code remainNumber} 缺省等于 {@code totalNumber}，入库后失效节目元数据缓存。
     *
     * @param ticketCategory 票档信息（programId 必填）
     * @return 新增后的票档
     */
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

    /**
     * 更新票档：价格/总票数/余票发生变化时，先断言无在途库存（有锁定或已售则抛错回滚），
     * 提交后失效库存与元数据缓存。
     *
     * @param ticketCategory 票档信息（id 必填）
     * @return 更新后的票档
     */
    @Transactional(rollbackFor = Exception.class)
    public TicketCategory updateTicketCategory(TicketCategory ticketCategory) {
        requireId(ticketCategory.getId());
        TicketCategory previous = ticketCategoryMapper.selectById(ticketCategory.getId());
        ticketCategoryMapper.updateById(ticketCategory);
        TicketCategory latest = ticketCategoryMapper.selectById(ticketCategory.getId());
        if (Objects.nonNull(latest)) {
            if (inventoryChanged(previous, latest)) {
                // 库存变更先校验：有锁定/已售座位时抛错回滚整个事务，避免缓存重建复活在途库存
                programService.assertNoLiveInventory(latest.getProgramId(), latest.getId());
                programService.evictProgramInventoryAfterCommit(latest.getProgramId());
            }
            programService.evictProgramMetadataAfterCommit(latest.getProgramId());
        }
        return latest;
    }

    /**
     * 删除票档：要求票档存在且无在途库存（锁定/已售座位），删除后失效库存与元数据缓存。
     *
     * @param ticketCategoryId 票档 id
     * @return true 表示删除成功
     * @throws TicketFlowFrameException 票档不存在或存在在途库存
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteTicketCategory(Long ticketCategoryId) {
        requireId(ticketCategoryId);
        TicketCategory ticketCategory = ticketCategoryMapper.selectById(ticketCategoryId);
        if (Objects.isNull(ticketCategory)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_CATEGORY_NOT_EXIST);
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
     * @throws TicketFlowFrameException 票档不存在（{@code TICKET_CATEGORY_NOT_EXIST}）或存在在途库存
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean resetTicketCategoryStock(Long ticketCategoryId) {
        requireId(ticketCategoryId);
        TicketCategory ticketCategory = ticketCategoryMapper.selectById(ticketCategoryId);
        if (Objects.isNull(ticketCategory)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_CATEGORY_NOT_EXIST);
        }
        programService.assertNoLiveInventory(ticketCategory.getProgramId(), ticketCategory.getId());
        ticketCategoryMapper.update(null, Wrappers.lambdaUpdate(TicketCategory.class)
                .eq(TicketCategory::getId, ticketCategoryId)
                .set(TicketCategory::getRemainNumber, ticketCategory.getTotalNumber()));
        programService.evictProgramInventoryAfterCommit(ticketCategory.getProgramId());
        programService.evictProgramMetadataAfterCommit(ticketCategory.getProgramId());
        return true;
    }

    /**
     * 批量新增座位：要求票档无在途库存，{@code sellStatus} 缺省为未售；返回插入条数并失效库存/元数据缓存。
     *
     * @param programId        节目 id
     * @param ticketCategoryId 票档 id
     * @param seatList         座位列表
     * @return 插入的座位条数
     */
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

    /**
     * 删除座位：座位不存在抛 {@code SEAT_NOT_EXIST}，仅未售座位可删除（否则 {@code SEAT_IS_NOT_NOT_SOLD}），
     * 且要求票档无在途库存；删除后失效库存与元数据缓存。
     *
     * @param seatId 座位 id
     * @return true 表示删除成功
     * @throws TicketFlowFrameException 座位不存在（{@code SEAT_NOT_EXIST}）、非未售（{@code SEAT_IS_NOT_NOT_SOLD}）或存在在途库存
     */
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

    /**
     * 把节目 id 写入布隆过滤器。
     * <p>
     * 过滤器是「可能存在」的概率结构，重复 add 只是重复置位，幂等且无副作用；
     * 写失败只记日志——DB 已经提交，不能因为缓存穿透防护没写进去就把管理端操作判失败。
     */
    private void addToBloomFilter(Long programId) {
        if (programId == null) {
            return;
        }
        try {
            bloomFilterHandler.add(String.valueOf(programId));
        } catch (Exception e) {
            log.error("节目写入布隆过滤器失败，详情页首次访问可能误报 PROGRAM_NOT_EXIST programId : {}",
                    programId, e);
        }
    }

    /**
     * 事务提交后再执行派生数据同步（ES 索引、布隆过滤器）。
     * <p>
     * 必须在 afterCommit：ES 是外部系统，同步失败不能回滚已提交的节目数据；
     * 同时又要保证只有 DB 真的提交了才写索引，否则会出现「索引里有、库里没有」的幽灵文档。
     */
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