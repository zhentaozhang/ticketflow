package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 用户id dto
 */
@Data
@Schema(description = "用户id入参")
public class UserIdDto {

    @Schema(description = "用户id")
    @NotNull
    private Long id;
}