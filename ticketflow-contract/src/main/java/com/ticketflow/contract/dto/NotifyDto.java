package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.Map;

/**
 * 支付回调通知 dto
 */
@Data
@Schema(description = "支付回调通知")
public class NotifyDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "支付渠道 alipay：支付宝 wx：微信")
    @NotNull
    private String channel;

    @Schema(description = "回调参数")
    @NotNull
    private Map<String, String> params;
}