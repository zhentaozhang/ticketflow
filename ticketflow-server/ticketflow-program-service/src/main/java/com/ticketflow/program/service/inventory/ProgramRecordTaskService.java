package com.ticketflow.program.service.inventory;


import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollectionUtil;
import lombok.RequiredArgsConstructor;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.dto.ProgramRecordTaskListDto;
import com.ticketflow.contract.dto.ProgramRecordTaskUpdateDto;
import com.ticketflow.program.entity.ProgramRecordTask;
import com.ticketflow.program.mapper.ProgramRecordTaskMapper;
import com.ticketflow.contract.vo.ProgramRecordTaskVo;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 节目对账记录任务服务。
 * order-service 在每次订单变更时创建记录，
 * 本服务接收查询/更新请求，与 ReconciliationTask 配合完成数据对账
 */
@Service
@RequiredArgsConstructor
public class ProgramRecordTaskService {

    /** 默认单页条数：单轮一次最多把 500 条任务带回来，避免 Feign 响应包被打爆。 */
    private static final int DEFAULT_PAGE_SIZE = 500;

    /** 单页硬上限：调用方传入再大也夹到 1000，防止一次拉全表。 */
    private static final int MAX_PAGE_SIZE = 1000;

    /** 状态更新按主键分批：IN 列表过长会让分片广播 SQL 解析/网络包变大。 */
    private static final int UPDATE_BATCH_SIZE = 200;

    /** handle_status=2（已处理），与 order-service 的 HandleStatus.YES_HANDLE 对齐。 */
    private static final int HANDLE_STATUS_YES = 2;

    private final ProgramRecordTaskMapper programRecordTaskMapper;
    
    /**
     * 按处理状态与创建时间查询对账记录列表。
     *
     * @param programRecordTaskListDto 对账记录查询参数
     * @return 对账记录 Vo 列表
     */
    public List<ProgramRecordTaskVo> select(ProgramRecordTaskListDto programRecordTaskListDto){
        int pageSize = programRecordTaskListDto.getLimit() == null
                ? DEFAULT_PAGE_SIZE
                : Math.min(Math.max(programRecordTaskListDto.getLimit(), 1), MAX_PAGE_SIZE);
        Long lastId = programRecordTaskListDto.getLastId();
        LambdaQueryWrapper<ProgramRecordTask> queryWrapper =
                Wrappers.lambdaQuery(ProgramRecordTask.class)
                        .eq(ProgramRecordTask::getHandleStatus, programRecordTaskListDto.getHandleStatus())
                        .le(ProgramRecordTask::getCreateTime, programRecordTaskListDto.getCreateTime())
                        .gt(lastId != null && lastId > 0, ProgramRecordTask::getId, lastId)
                        .orderByAsc(ProgramRecordTask::getId)
                        .last("limit " + pageSize);
        List<ProgramRecordTask> programRecordTaskList = programRecordTaskMapper.selectList(queryWrapper);
        return programRecordTaskList.stream().map(programRecordTask -> {
            ProgramRecordTaskVo programRecordTaskVo = new ProgramRecordTaskVo();
            BeanUtil.copyProperties(programRecordTask, programRecordTaskVo);
            return programRecordTaskVo;
        }).toList();
    }
    
    /**
     * 清理已处理且早于 cutoff 的对账记录（数据治理任务调用）。
     * 只删 handle_status=2 的记录：未处理的必须留给对账任务，不能因为过期一起删掉。
     *
     * @return 实际删除行数
     */
    public int purgeHandledBefore(java.util.Date cutoff, int batchSize) {
        int size = Math.max(1, batchSize);
        int deleted = 0;
        // 用原生 DELETE 而不是 deleteBatchIds：全局逻辑删除会把后者翻译成 UPDATE status=0，
        // "清理了 N 行"只是假象，表会一直长。
        //
        // 先 select 主键再按主键删，而不是 DELETE ... LIMIT：ShardingSphere 5.3.2 不支持后者。
        // 选主键时带上分片键之外的条件也没问题——本表按 program_id 分片，条件里没有分片键时
        // ShardingSphere 会广播到四张物理表，正是我们要的效果。
        while (true) {
            List<ProgramRecordTask> batch = programRecordTaskMapper.selectList(
                    Wrappers.lambdaQuery(ProgramRecordTask.class)
                            .select(ProgramRecordTask::getId)
                            .eq(ProgramRecordTask::getHandleStatus, HANDLE_STATUS_YES)
                            .lt(ProgramRecordTask::getCreateTime, cutoff)
                            .last("limit " + size));
            if (CollectionUtil.isEmpty(batch)) {
                return deleted;
            }
            List<Long> ids = batch.stream().map(ProgramRecordTask::getId).toList();
            int affected = programRecordTaskMapper.purgeByIds(ids);
            deleted += affected;
            // 一行都没删掉说明条件与物理行不匹配（例如 status=0 已被逻辑删除），
            // 继续循环只会反复选中同一批，直接退出避免死循环。
            if (affected < ids.size()) {
                return deleted;
            }
        }
    }

    /**
     * 统计符合清理条件的行数（dry-run 用）。
     * <p>
     * dry-run 的价值就是"先看清量级再决定要不要真删"，所以它必须真的查一次 count，
     * 而不是只打一行日志。
     */
    public long countHandledBefore(java.util.Date cutoff) {
        Long count = programRecordTaskMapper.selectCount(
                Wrappers.lambdaQuery(ProgramRecordTask.class)
                        .eq(ProgramRecordTask::getHandleStatus, HANDLE_STATUS_YES)
                        .lt(ProgramRecordTask::getCreateTime, cutoff));
        return count == null ? 0L : count;
    }

    /**
     * 按创建时间批量更新处理状态。
     * 用于对账任务处理完成后标记已处理。
     *
     * @param programRecordTaskUpdateDto 对账记录更新参数
     * @return 受影响行数
     */
    @Transactional(rollbackFor = Exception.class)
    public Integer updateByCreateTime(ProgramRecordTaskUpdateDto programRecordTaskUpdateDto){
        Set<Long> idSet = programRecordTaskUpdateDto.getIdSet();
        if (CollectionUtil.isEmpty(idSet)) {
            return 0;
        }
        ProgramRecordTask updateProgramRecordTask = new ProgramRecordTask();
        updateProgramRecordTask.setHandleStatus(programRecordTaskUpdateDto.getAfterHandleStatus());
        List<Long> idList = new ArrayList<>(idSet);
        int affected = 0;
        for (int from = 0; from < idList.size(); from += UPDATE_BATCH_SIZE) {
            int to = Math.min(from + UPDATE_BATCH_SIZE, idList.size());
            affected += programRecordTaskMapper.update(updateProgramRecordTask,
                    Wrappers.lambdaUpdate(ProgramRecordTask.class)
                            .eq(ProgramRecordTask::getHandleStatus, programRecordTaskUpdateDto.getBeforeHandleStatus())
                            .in(ProgramRecordTask::getId, idList.subList(from, to)));
        }
        return affected;
    }
}