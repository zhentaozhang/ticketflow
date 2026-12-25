package com.ticketflow.contract.vo;

import lombok.Data;

/**
 * 虚拟排队室结果。
 */
@Data
public class WaitingRoomVo {

    private Long programId;

    private Long seq;

    private Long cursor;

    private Boolean admitted;

    private Long aheadCount;

    private Long estimatedSeconds;

    private String admissionPass;
}
