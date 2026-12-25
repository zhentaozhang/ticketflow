package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 渠道数据 vo
 */
@Data
@Schema(description = "渠道数据")
public class GetChannelDataVo {

    @Schema(description = "id")
    private Long id;

    @Schema(description = "名称")
    private String name;

    @Schema(description = "code码")
    private String code;

    @Schema(description = "介绍")
    private String introduce;

    @Schema(description = "装填 1:正常 0:禁用")
    private Integer status;

    @Schema(description = "rsa签名公钥")
    private String signPublicKey;

    @Schema(description = "rsa签名私钥")
    private String signSecretKey;

    @Schema(description = "aes私钥")
    private String aesKey;

    @Schema(description = "rsa参数公钥")
    private String dataPublicKey;

    @Schema(description = "rsa参数私钥")
    private String dataSecretKey;

    @Schema(description = "token秘钥")
    private String tokenSecret;
}