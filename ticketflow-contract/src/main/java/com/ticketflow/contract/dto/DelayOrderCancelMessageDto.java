package com.ticketflow.contract.dto;

import lombok.Data;

/**
 * DelayOrderCancelMessageDto
 */
@Data
public class DelayOrderCancelMessageDto {

    private Long messageTraceId;
    
    private Long messageId;
    
    private Long programId;
    
    private Long orderNumber;
}
