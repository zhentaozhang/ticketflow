package com.ticketflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 批量处理异常/死信消息入参
 */
@Data
@Schema(description = "批量处理异常/死信消息")
public class BatchExecuteExceptionMessageDto {

    /**
     * 消息 id 列表。
     * <p>
     * <b>为什么必须有上限</b>：单条重投要读一次记录、往队列投一次、再更新一次状态。
     * 1 万条就是 1 万轮这样的串行操作，并且全部在请求线程上跑——一次误操作能把 worker 占满，
     * 而这条接口是"人工处理死信"的运维入口，本来就不该承担批量作业的职责。
     * 超过 200 条请分批调用。
     */
    @Schema(description = "消息Id列表（单次最多 200 条）")
    @NotEmpty(message = "消息Id列表不能为空")
    @Size(max = 200, message = "单次最多处理 200 条消息，请分批调用")
    private List<Long> messageIdList;
}