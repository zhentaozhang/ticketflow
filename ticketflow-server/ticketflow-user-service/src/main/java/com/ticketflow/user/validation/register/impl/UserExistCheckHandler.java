package com.ticketflow.user.validation.register.impl;

import com.ticketflow.contract.dto.UserRegisterDto;
import lombok.RequiredArgsConstructor;
import com.ticketflow.user.service.UserService;
import com.ticketflow.user.validation.register.AbstractUserRegisterCheckHandler;
import org.springframework.stereotype.Component;

/**
 * 组合验证链：检查用户是否已存在。
 * 通过手机号查 DB，已存在则抛出 USER_EXIST 异常
 */
@Component
@RequiredArgsConstructor
public class UserExistCheckHandler extends AbstractUserRegisterCheckHandler {

    private final UserService userService;
    @Override
    public void execute(final UserRegisterDto userRegisterDto) {
        userService.doExist(userRegisterDto.getMobile());
    }

    @Override
    public Integer executeTier() {
        return 2;
    }

    @Override
    public Integer executeOrder() {
        return 2;
    }
}
