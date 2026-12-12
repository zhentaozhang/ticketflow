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
     * 真实删除节目对账记录任务数据
     * @return 结果
     * */
    Integer relDelProgramRecordTask();
}
