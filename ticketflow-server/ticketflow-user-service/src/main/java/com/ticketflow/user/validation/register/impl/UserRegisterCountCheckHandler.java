package com.ticketflow.user.validation.register.impl;

import com.ticketflow.contract.dto.UserRegisterDto;
import lombok.RequiredArgsConstructor;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.user.validation.register.AbstractUserRegisterCheckHandler;
import com.ticketflow.user.service.RegisterMobileLimiter;
import com.ticketflow.user.service.RequestCounter;
import org.springframework.stereotype.Component;

/**
 * 组合验证链：检查单日同一手机号的注册量。
 * <p>
 * 用 {@link RegisterMobileLimiter}（Redis 计数 + 手机号维度 + 单日窗口），
 * <b>不能</b>用 {@link RequestCounter}：后者是"本机每秒峰值保护"，不分维度、每副本各算一份，
 * 拿它当"同一手机号单日注册量"等于手机号维度零限制，而一次营销打满每秒阈值时正常用户全被拒。
 */
@Component
@RequiredArgsConstructor
public class UserRegisterCountCheckHandler extends AbstractUserRegisterCheckHandler {

    private final RegisterMobileLimiter registerMobileLimiter;
    private final RequestCounter requestCounter;

    @Override
    protected void execute(final UserRegisterDto param) {
        // 本机每秒峰值保护：只拦"整机被刷爆"，不代表任何业务维度
        RequestCounter localCounter = requestCounter;
        if (localCounter.onRequest()) {
            throw new TicketFlowFrameException(BaseCode.USER_REGISTER_FREQUENCY);
        }
        // 业务频控：同一手机号单日的注册尝试次数（跨副本）
        if (registerMobileLimiter.isOverLimit(param.getMobile())) {
            throw new TicketFlowFrameException(BaseCode.USER_REGISTER_FREQUENCY);
        }
    }

    @Override
    public Integer executeTier() {
        return 2;
    }

    @Override
    public Integer executeOrder() {
        return 1;
    }
}