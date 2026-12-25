package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
/**
 * 用户和购票人查询 dto
 */
@Data
@Schema(description = "查询用户以及用户下购票人集合入参")
public class UserGetAndTicketUserListDto {
    
    @Schema(description = "用户id")
    @NotNull
    private Long userId;
}