package com.ticketflow.user.validation.register.impl;

import com.ticketflow.contract.dto.UserRegisterDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.user.service.CaptchaVerifier;
import com.ticketflow.user.validation.register.AbstractUserRegisterCheckHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 组合验证链：注册时校验验证码。
 * <p>
 * 校验规则（是否需要验证、凭据一次性、事务后销毁）全部收敛在 {@link CaptchaVerifier}，
 * 登录走同一个类——两处各写一遍的话，"是否需要验证码"的判定口径迟早会分叉。
 */
@Component
@RequiredArgsConstructor
public class UserRegisterVerifyCaptcha extends AbstractUserRegisterCheckHandler {

    private final CaptchaVerifier captchaVerifier;

    @Override
    protected void execute(UserRegisterDto param) {
        // ① 两次密码是否一致
        String password = param.getPassword();
        String confirmPassword = param.getConfirmPassword();
        if (!password.equals(confirmPassword)) {
            throw new TicketFlowFrameException(BaseCode.TWO_PASSWORDS_DIFFERENT);
        }
        // ② 验证码校验（是否需要验证由服务端通过 checkNeedCaptcha.lua 判定）
        captchaVerifier.verify(param.getCaptchaId(), param.getCaptchaVerification());
    }

    @Override
    public Integer executeTier() {
        return 1;
    }   // Tier 1

    @Override
    public Integer executeOrder() {
        return 1;
    }   // 第 1 个执行
}
