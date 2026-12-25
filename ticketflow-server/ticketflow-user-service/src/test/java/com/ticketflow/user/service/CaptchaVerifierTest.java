package com.ticketflow.user.service;

import com.ticketflow.captcha.model.common.ResponseModel;
import com.ticketflow.captcha.model.vo.CaptchaVO;
import com.ticketflow.captcha.service.CaptchaService;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.user.service.enums.VerifyCaptcha;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证码校验器（注册与登录共用）。
 * <p>
 * 这里测的是<b>规则</b>，不是某个入口：凭据必须存在、是否需要验证由服务端判定、
 * 框架应答码要映射成本项目的码。注册和登录都走这一个类，所以这里测一遍就够了。
 */
@ExtendWith(MockitoExtension.class)
class CaptchaVerifierTest {

    @Mock
    private CaptchaService captchaService;

    @Mock
    private RedisCache redisCache;

    private CaptchaVerifier verifier;

    @BeforeEach
    void setUp() {
        verifier = new CaptchaVerifier(captchaService, redisCache);
    }

    @Test
    @DisplayName("没有 captchaId 直接拒：不允许客户端自带一个免校验标记")
    void missingCaptchaIdRejected() {
        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                () -> verifier.verify(null, null));
        assertEquals(BaseCode.VERIFY_CAPTCHA_ID_NOT_EXIST.getCode(), ex.getCode());
        verify(captchaService, never()).verification(any());
    }

    @Test
    @DisplayName("服务端要求验证但没传票据：拒，且不调框架")
    void requiredButVerificationEmpty() {
        when(redisCache.get(any(), eq(String.class))).thenReturn(VerifyCaptcha.YES.getValue());

        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                () -> verifier.verify("captcha-1", null));
        assertEquals(BaseCode.VERIFY_CAPTCHA_EMPTY.getCode(), ex.getCode());
        verify(captchaService, never()).verification(any());
    }

    @Test
    @DisplayName("服务端不要求验证：直接通过，不调框架")
    void notRequiredSkipsFramework() {
        when(redisCache.get(any(), eq(String.class))).thenReturn(VerifyCaptcha.NO.getValue());

        assertDoesNotThrow(() -> verifier.verify("captcha-1", null));
        verify(captchaService, never()).verification(any());
    }

    @Test
    @DisplayName("要求验证且票据正确：通过并调框架一次")
    void verificationPasses() {
        when(redisCache.get(any(), eq(String.class))).thenReturn(VerifyCaptcha.YES.getValue());
        when(captchaService.verification(any())).thenReturn(ResponseModel.success());

        assertDoesNotThrow(() -> verifier.verify("captcha-1", "ticket"));
        verify(captchaService).verification(any(CaptchaVO.class));
    }

    @Test
    @DisplayName("框架应答码映射到项目码，不外泄框架内部码")
    void frameworkCodesMapToProjectCodes() {
        assertMapped("6110", BaseCode.VERIFY_CAPTCHA_EXPIRED);
        assertMapped("6112", BaseCode.VERIFY_CAPTCHA_UNAVAILABLE);
        assertMapped("6113", BaseCode.VERIFY_CAPTCHA_UNAVAILABLE);
        assertMapped("1001", BaseCode.VERIFY_CAPTCHA_FAILED);
        assertMapped("9999", BaseCode.VERIFY_CAPTCHA_FAILED);
    }

    private void assertMapped(String repCode, BaseCode expected) {
        when(redisCache.get(any(), eq(String.class))).thenReturn(VerifyCaptcha.YES.getValue());
        ResponseModel failure = new ResponseModel();
        failure.setRepCode(repCode);
        failure.setRepMsg("验证失败");
        when(captchaService.verification(any())).thenReturn(failure);

        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                () -> verifier.verify("captcha-1", "ticket"));
        assertEquals(expected.getCode(), ex.getCode(), "repCode " + repCode + " 映射错误");
    }
}
