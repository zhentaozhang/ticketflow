package com.ticketflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 消息id dto
 */
@Data
@Schema(description = "消息id")
public class MessageIdDto {
    
    @Schema(description = "消息id")
    @NotNull
    private Long messageId;
}