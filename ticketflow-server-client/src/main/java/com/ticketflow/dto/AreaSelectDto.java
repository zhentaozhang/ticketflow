package com.ticketflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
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
    private List<Long> idList;
}