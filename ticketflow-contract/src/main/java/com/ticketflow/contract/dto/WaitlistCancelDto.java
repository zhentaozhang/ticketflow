package com.ticketflow.contract.dto;

import lombok.Data;

/**
 * 候补取消请求。
 */
@Data
public class WaitlistCancelDto {

    private Long waitlistNo;
}
