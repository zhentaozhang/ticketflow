package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 票核销请求。qrCode 由出票时生成，格式为 base64url(keyId|ticketNo|orderNumber|signature)。
 */
@Data
@Schema(description = "票核销")
public class TicketVerifyDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "票面二维码内容")
    @NotBlank
    private String qrCode;

    @Schema(description = "已废弃：服务端忽略客户端值，使用网关注入身份", hidden = true)
    private String verifyBy;
}
