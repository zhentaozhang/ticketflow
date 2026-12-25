package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 购票人 dto
 */
@Data
@Schema(description = "购票人")
public class TicketUserDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "用户id")
    @NotNull
    private Long userId;
    
    @Schema(description = "用户真实名字")
    @NotBlank
    private String relName;
    
    @Schema(description = "证件类型 1:身份证 2:港澳台居民居住证 3:港澳居民来往内地通行证 4:台湾居民来往内地通行证 5:护照 6:外国人永久居住证")
    @NotNull
    private Integer idType;
    
    @Schema(description = "证件号码")
    @NotBlank
    private String idNumber;
}