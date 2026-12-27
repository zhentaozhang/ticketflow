package com.ticketflow.user.controller;

import com.ticketflow.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.user.dto.UserAuthenticationDto;
import com.ticketflow.contract.dto.UserGetAndTicketUserListDto;
import com.ticketflow.user.dto.UserIdDto;
import com.ticketflow.user.dto.UserLoginDto;
import com.ticketflow.user.dto.UserLogoutDto;
import com.ticketflow.user.dto.UserRegisterDto;
import com.ticketflow.user.dto.UserUpdateDto;
import com.ticketflow.user.dto.UserUpdateEmailDto;
import com.ticketflow.user.dto.UserUpdateMobileDto;
import com.ticketflow.user.dto.UserUpdatePasswordDto;
import com.ticketflow.user.service.UserService;
import com.ticketflow.threadlocal.RequestIdentity;
import com.ticketflow.contract.vo.UserGetAndTicketUserListVo;
import com.ticketflow.user.vo.UserLoginVo;
import com.ticketflow.contract.vo.UserVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户 API——注册/登录/退出/信息查询
 */
@RestController
@RequestMapping("/user")
@Tag(name = "user", description = "用户")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;
    /**
     * 查询当前登录用户信息；用户 id 以网关注入身份为准，忽略请求体。
     */
    @Operation(summary = "查询(通过id)")
    @PostMapping(value = "/get/id")
    public ApiResponse<UserVo> getById(@Valid @RequestBody UserIdDto userIdDto) {
        userIdDto.setId(RequestIdentity.requireUserId());
        return ApiResponse.ok(userService.getById(userIdDto));
    }

    /**
     * 注册：组合校验链（验证码/手机号占用/频控）→ 分布式锁 → 手机凭证占位 → 用户主体落库
     * → 写入布隆过滤器；主体落库失败时补偿删除手机凭证。
     */
    @Operation(summary = "注册")
    @PostMapping(value = "/register")
    public ApiResponse<Boolean> register(@Valid @RequestBody UserRegisterDto userRegisterDto) {
        return ApiResponse.ok(userService.register(userRegisterDto));
    }

    /**
     * 登录：验证码校验 → 手机号/邮箱定位用户（错误计数 ≥5 拒绝）→ 密码校验 →
     * 写会话并签发 JWT。
     */
    @Operation(summary = "登录")
    @PostMapping(value = "/login")
    public ApiResponse<UserLoginVo> login(@Valid @RequestBody UserLoginDto userLoginDto) {
        return ApiResponse.ok(userService.login(userLoginDto));
    }

    /**
     * 退出登录：解析 token 得到 userId，使该渠道会话失效。
     */
    @Operation(summary = "退出登录")
    @PostMapping(value = "/logout")
    public ApiResponse<Boolean> logout(@Valid @RequestBody UserLogoutDto userLogoutDto) {
        return ApiResponse.ok(userService.logout(userLogoutDto));
    }

    /**
     * 修改普通资料（昵称/性别）：显式白名单赋值，用户 id 以网关注入身份为准。
     */
    @Operation(summary = "修改个人信息")
    @PostMapping(value = "/update")
    public ApiResponse<Void> update(@Valid @RequestBody UserUpdateDto userUpdateDto) {
        // 身份来自网关验签后注入的请求头，请求体里的 id 一律忽略，避免越权改他人资料
        userUpdateDto.setId(RequestIdentity.requireUserId());
        userService.update(userUpdateDto);
        return ApiResponse.ok();
    }

    /**
     * 修改密码：校验原密码后写入新哈希，并立即使当前会话失效。
     */
    @Operation(summary = "修改密码")
    @PostMapping(value = "/update/password")
    public ApiResponse<Void> updatePassword(@Valid @RequestBody UserUpdatePasswordDto userUpdatePasswordDto) {
        userUpdatePasswordDto.setId(RequestIdentity.requireUserId());
        userService.updatePassword(userUpdatePasswordDto);
        return ApiResponse.ok();
    }

    /**
     * 换绑邮箱：判重后先写新邮箱凭证占位再更新主表（失败补偿），删除旧映射并使会话失效。
     */
    @Operation(summary = "修改邮箱")
    @PostMapping(value = "/update/email")
    public ApiResponse<Void> updateEmail(@Valid @RequestBody UserUpdateEmailDto userUpdateEmailDto) {
        // 分片键不可直接 UPDATE，改绑邮箱同样只能作用于当前登录用户
        userUpdateEmailDto.setId(RequestIdentity.requireUserId());
        userService.updateEmail(userUpdateEmailDto);
        return ApiResponse.ok();
    }

    /**
     * 换绑手机号：判重（布隆 + 库）后写新手机凭证占位再更新主表（失败补偿），删除旧映射、
     * 新号写入布隆并使会话失效。
     */
    @Operation(summary = "修改手机号")
    @PostMapping(value = "/update/mobile")
    public ApiResponse<Void> updateMobile(@Valid @RequestBody UserUpdateMobileDto userUpdateMobileDto) {
        userUpdateMobileDto.setId(RequestIdentity.requireUserId());
        userService.updateMobile(userUpdateMobileDto);
        return ApiResponse.ok();
    }

    /**
     * 实名信息补录：仅允许提交一次，已认证用户直接拒绝。
     */
    @Operation(summary = "实名认证")
    @PostMapping(value = "/authentication")
    public ApiResponse<Void> authentication(@Valid @RequestBody UserAuthenticationDto userAuthenticationDto) {
        userAuthenticationDto.setId(RequestIdentity.requireUserId());
        userService.authentication(userAuthenticationDto);
        return ApiResponse.ok();
    }


    /**
     * 内部接口（仅订单服务调用）：查询用户信息与常用观演人列表。
     */
    @Operation(summary = "查询用户和购票人集合(只提供给服务内部调用，不提供给前端)")
    @PostMapping(value = "/get/user/ticket/list")
    public ApiResponse<UserGetAndTicketUserListVo> getUserAndTicketUserList(@Valid @RequestBody UserGetAndTicketUserListDto userGetAndTicketUserListDto) {
        return ApiResponse.ok(userService.getUserAndTicketUserList(userGetAndTicketUserListDto));
    }


}
