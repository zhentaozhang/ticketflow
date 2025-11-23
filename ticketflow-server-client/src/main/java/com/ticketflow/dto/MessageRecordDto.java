package com.ticketflow.dto;

import com.ticketflow.page.BasePageDto;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 消息记录 dto
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "消息记录")
public class MessageRecordDto extends BasePageDto {
    
    @Schema(description = "消息业务id")
    private Long messageBusinessesId;

    @Schema(description = "消息类型")
    private Integer messageType;

    @Schema(description = "发送状态")
    private Integer messageSendStatus;

    /**
     * 对账状态 1未对账 2对账成功 3对账失败/已转死信人工处理
     */
    @Schema(description = "对账状态")
    private Integer reconciliationStatus;
}
