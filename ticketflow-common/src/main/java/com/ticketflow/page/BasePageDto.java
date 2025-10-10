package com.ticketflow.page;


import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 通用分页请求参数。
 **/
@Data
public class BasePageDto {

    @Schema(description = "页码")
    @NotNull
    private Integer pageNumber;

    @Schema(description = "页大小")
    @NotNull
    private Integer pageSize;
}
