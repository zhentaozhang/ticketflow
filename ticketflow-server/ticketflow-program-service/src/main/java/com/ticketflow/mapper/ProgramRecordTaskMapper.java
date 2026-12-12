package com.ticketflow.mapper;


import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketflow.entity.ProgramRecordTask;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 节目对账记录任务表 Mapper
 */
public interface ProgramRecordTaskMapper extends BaseMapper<ProgramRecordTask> {
    /**
     * 批量写入对账任务：同一批通常属于同一节目，可显著减少下单后的 DB 往返。
     */
    int insertBatch(@Param("list") List<ProgramRecordTask> list);

    /**
     * 物理删除已处理且早于 cutoff 的对账记录（每批最多 batchSize 行）。
     * <p>
     * 必须走原生 DELETE：全局 logic-delete-field 会把 BaseMapper 的删除翻译成
     * {@code UPDATE status=0}，行还在表里，治理任务的目标（释放磁盘/让表收缩）达不到。
     * 只删 handle_status=2，未处理的留给对账任务。
     *
     * @param cutoff    创建时间上界
     * @param batchSize 单批上限
     * @return 实际删除行数
     */
    int purgeHandledBefore(@Param("cutoff") java.util.Date cutoff, @Param("batchSize") int batchSize);

    /**
     * 历史方法，仅处理 handle_status=2（已处理）的记录。
     * <p>
     * 之前它是 {@code handle_status in (1,2)}，会把"还没对完账"的证据一起删掉；
     * 现在没有调用方，保留签名只为兼容；新代码请用 {@link #purgeHandledBefore}。
     *
     * @return 结果
     * */
    Integer relDelProgramRecordTask();
}