package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 用户实名认证 dto
 */
@Data
@Schema(description = "用户实名认证")
public class UserAuthenticationDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    
    @Schema(description = "用户id")
    @NotNull
    private Long id;
    
    @Schema(description = "用户真实名字")
    @NotBlank
    private String relName;
    
    @Schema(description = "身份证号码")
    @NotBlank
    private String idNumber;
    
}