package com.ticketflow.validation.register.impl;

import com.ticketflow.captcha.model.common.ResponseModel;
import com.ticketflow.captcha.model.vo.CaptchaVO;
import com.ticketflow.captcha.service.CaptchaService;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.util.StringUtil;
import com.ticketflow.dto.UserRegisterDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.service.enums.VerifyCaptcha;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.validation.register.AbstractUserRegisterCheckHandler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 组合验证链：注册时校验验证码。
 * 验证 RequestCounter 触发的验证码是否匹配
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserRegisterVerifyCaptcha extends AbstractUserRegisterCheckHandler {

    private final CaptchaService captchaService;
    private final RedisCache redisCache;
    @Override
    protected void execute(UserRegisterDto param) {
        // ① 两次密码是否一致
        String password = param.getPassword();
        String confirmPassword = param.getConfirmPassword();
        if (!password.equals(confirmPassword)) {
            throw new TicketFlowFrameException(BaseCode.TWO_PASSWORDS_DIFFERENT);
        }
        // ② 验证码校验（通过 redis 取配置，判断是否需要验证）
        String verifyCaptcha = redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.VERIFY_CAPTCHA_ID, param.getCaptchaId()), String.class);
        if (StringUtil.isEmpty(verifyCaptcha)) {
            throw new TicketFlowFrameException(BaseCode.VERIFY_CAPTCHA_ID_NOT_EXIST);
        }
        if (VerifyCaptcha.YES.getValue().equals(verifyCaptcha)) {
            if (StringUtil.isEmpty(param.getCaptchaVerification())) {
                throw new TicketFlowFrameException(BaseCode.VERIFY_CAPTCHA_EMPTY);
            }
            log.info("传入的captchaVerification:{}", param.getCaptchaVerification());
            CaptchaVO captchaVO = new CaptchaVO();
            captchaVO.setCaptchaVerification(param.getCaptchaVerification());
            // 把业务主体一起带上：凭据里若绑定了 captchaId，这里才是唯一能与它比对的地方。
            captchaVO.setCaptchaId(param.getCaptchaId());
            ResponseModel responseModel = captchaService.verification(captchaVO);
            if (!responseModel.isSuccess()) {
                // 验证码框架的应答码是字符串（6110/6111/6112/6113），映射到本项目统一的 BaseCode，
                // 不再让异常构造器去 Integer.parseInt 一个非数字的码值。
                throw new TicketFlowFrameException(toBaseCode(responseModel.getRepCode()));
            }
        }
        // ③ 验证成功后物理销毁凭据（一次性消费），杜绝重放注册。
        // 但必须等到注册事务提交之后再删：Redis 不参与 DB 事务，若主表插入失败回滚，
        // captchaId 已被烧掉，用户重试时必须重新取验证码——纯体验缺陷，且没有任何补偿。
        deleteCaptchaAfterCommit(param.getCaptchaId());
    }

    /**
     * 注册事务提交后再销毁验证码凭据。
     * <p>
     * 事务外（无同步活动）时立即删除；事务内注册 afterCommit 回调。
     */
    private void deleteCaptchaAfterCommit(String captchaId) {
        Runnable delete = () -> {
            try {
                redisCache.del(RedisKeyBuild.createRedisKey(RedisKeyManage.VERIFY_CAPTCHA_ID, captchaId));
            } catch (Exception e) {
                log.warn("销毁验证码凭据失败 captchaId : {}", captchaId, e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    delete.run();
                }
            });
            return;
        }
        delete.run();
    }

    /**
     * 把验证码框架的字符串应答码映射为项目统一的错误码。
     * 未识别的码按"校验失败"处理，避免把框架内部码泄漏到前端。
     */
    private BaseCode toBaseCode(String repCode) {
        if (repCode == null) {
            return BaseCode.VERIFY_CAPTCHA_FAILED;
        }
        return switch (repCode) {
            case "6110" -> BaseCode.VERIFY_CAPTCHA_EXPIRED;
            case "6112", "6113" -> BaseCode.VERIFY_CAPTCHA_UNAVAILABLE;
            default -> BaseCode.VERIFY_CAPTCHA_FAILED;
        };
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