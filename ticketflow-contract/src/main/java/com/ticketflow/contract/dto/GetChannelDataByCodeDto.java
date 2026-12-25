package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import jakarta.validation.constraints.NotBlank;

/**
 * 渠道数据查询 dto
 */
@Data
@Schema(description = "渠道数据查询")
public class GetChannelDataByCodeDto {

    @Schema(description = "code码")
    @NotBlank
    private String code;

}