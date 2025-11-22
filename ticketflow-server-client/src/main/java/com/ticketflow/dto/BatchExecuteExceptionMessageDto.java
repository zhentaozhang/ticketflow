package com.ticketflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/**
 * 批量处理异常/死信消息入参
 */
@Data
@Schema(description = "批量处理异常/死信消息")
public class BatchExecuteExceptionMessageDto {

    @Schema(description = "消息Id列表")
    @NotEmpty(message = "消息Id列表不能为空")
    private List<Long> messageIdList;
}