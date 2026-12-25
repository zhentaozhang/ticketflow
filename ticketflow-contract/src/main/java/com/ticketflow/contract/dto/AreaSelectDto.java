package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 地区列表查询 dto
 */
@Data
@Schema(description = "AreaSelectDto")
public class AreaSelectDto {

    @Schema(description = "id集合")
    @NotNull
    @Size(max = 200, message = "最多查询 200 个区域")
    private List<Long> idList;
}