package com.ticketflow.order.dto;

import lombok.Data;

/**
 * 候补取消请求。
 */
@Data
public class WaitlistCancelDto {

    private Long waitlistNo;
}
