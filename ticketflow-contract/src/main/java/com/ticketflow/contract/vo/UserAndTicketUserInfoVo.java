package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;
/**
 * 用户和购票人 vo
 */
@Data
@Schema(description = "用户和购票人集合数据")
public class UserAndTicketUserInfoVo {
    
    @Schema(description = "用户")
    private UserInfoVo userInfoVo;
    
    @Schema(description = "购票人集合")
    private List<TicketUserInfoVo> ticketUserInfoVoList;
}