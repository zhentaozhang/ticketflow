package com.ticketflow.contract.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 票据数据操作 dto
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TicketCategoryCountDto {
    
    /**
     * 票档id
     */
    private Long ticketCategoryId;
    
    /**
     * 数量
     */
    private Long count;
}
