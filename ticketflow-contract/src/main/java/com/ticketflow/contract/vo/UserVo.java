package com.ticketflow.contract.vo;

import cn.hutool.core.util.DesensitizedUtil;
import com.ticketflow.util.StringUtil;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 用户信息VO。用户基本信息展示，包括昵称、手机号、邮箱等。
 */

@Data
@Schema(description = "用户数据")
public class UserVo {
    
    @Schema(description = "用户id")
    private Long id;
    
    @Schema(description = "用户名字")
    private String name;
    
    @Schema(description = "用户真实名字")
    private String relName;
    
    @Schema(description = "1:男 2:女")
    private Integer gender;
    
    @Schema(description = "用户手机号")
    private String mobile;
    
    @Schema(description = "是否邮箱认证 1:已验证 0:未验证")
    private Integer emailStatus;
    
    @Schema(description = "邮箱地址")
    private String email;
    
    @Schema(description = "是否实名认证 1:已验证 0:未验证")
    private Integer relAuthenticationStatus;
    
    @Schema(description = "身份证号码")
    private String idNumber;
    
    @Schema(description = "收货地址")
    private String address;
    
    public String getIdNumber() {
        if (StringUtil.isNotEmpty(idNumber)) {
            return DesensitizedUtil.idCardNum(idNumber, 4, 4);
        }else {
            return idNumber;
        }
    }
    
    public String getMobile() {
        if (StringUtil.isNotEmpty(mobile)) {
            return DesensitizedUtil.mobilePhone(mobile);
        }else {
            return mobile;    
        }
    }
}
