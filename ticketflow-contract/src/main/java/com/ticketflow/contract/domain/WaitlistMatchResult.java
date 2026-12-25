package com.ticketflow.contract.domain;

import lombok.Data;

import java.util.List;

/**
 * 候补暗池撮合命中结果。
 */
@Data
public class WaitlistMatchResult {

    private Long waitlistNo;

    private Long userId;

    private Long orderNumber;

    private Integer count;

    private List<Integer> denseIndices;

    private List<Long> seatIds;
}
