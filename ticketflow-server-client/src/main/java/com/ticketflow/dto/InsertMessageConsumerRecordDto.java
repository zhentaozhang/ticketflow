package com.ticketflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 添加消息消费记录 dto
 */
@Data
@Schema(description = "添加消息消费记录")
public class InsertMessageConsumerRecordDto {
    
    @Schema(description = "消息类型")
    @NotNull
    private Integer messageType;
    
    @Schema(description = "消息的链路id")
    @NotNull
    private Long messageTraceId;
    
    @Schema(description = "消息业务id")
    @NotNull
    private Long messageBusinessesId;
    
    @Schema(description = "消息id")
    @NotNull
    private Long messageId;
    
    @Schema(description = "消息topic")
    @NotBlank
    private String messageTopic;
    
    @Schema(description = "消息内容")
    @NotBlank
    private String messageContent;
}