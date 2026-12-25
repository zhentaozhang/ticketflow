package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 用户更新 dto。
 * <p>
 * <b>只保留"普通资料"字段</b>。update 走的是 "copyProperties + updateById"，
 * 手机号、真实姓名、身份证号若放在这里，等于给了它们一条绕过全部业务约束的旁路：
 * <ul>
 *   <li>手机号：只改 d_user.mobile，不动 d_user_mobile 映射表 —— 用户"改了号还是用旧号登录"，
 *       新号若已被他人占用还会撞 uk_mobile 直接 500；正确入口是 /user/update/mobile；</li>
 *   <li>真实姓名/身份证号：实名认证后仍可随意改，而 rel_authentication_status 仍是 YES，
 *       实名数据与认证结论彻底脱钩。</li>
 * </ul>
 * 需要改这些字段请走各自的专用接口（有锁、有唯一键判重、有会话失效），不要从这里放开。
 */
@Data
@Schema(description = "修改用户")
public class UserUpdateDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    
    @Schema(description = "用户id（由网关按登录态注入，请求体中的值会被忽略）")
    private Long id;
    
    @Schema(description = "用户名字")
    private String name;

    @Schema(description = "性别 1:男 2:女")
    private Integer gender;
}