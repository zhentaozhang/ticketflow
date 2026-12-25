package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.Date;

/**
 * 节目对账记录任务 dto
 */
@Data
@Schema(description = "节目对账记录查询任务")
public class ProgramRecordTaskListDto {
    
    @Schema(description = "创建时间")
    @NotNull
    private Date createTime;
    
    @Schema(description = "处理状态 1:未处理 2:已处理")
    @NotNull
    private Integer handleStatus;

    /**
     * 游标：只返回主键 id 大于该值的记录，按 id 升序。
     * 为空时从第一页开始。用游标而不是 offset，避免深分页在分片广播下越翻越慢。
     */
    @Schema(description = "游标（上一页最后一条记录的主键 id）")
    private Long lastId;

    /**
     * 单页条数。为空时由服务端按默认值兜底；服务端会再夹紧上限，防止调用方传入超大值。
     */
    @Schema(description = "单页条数")
    private Integer limit;
}