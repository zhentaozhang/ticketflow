package com.ticketflow.user.service;

import com.ticketflow.captcha.model.common.ResponseModel;
import com.ticketflow.captcha.model.vo.CaptchaVO;
import com.ticketflow.captcha.service.CaptchaService;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.user.enums.VerifyCaptcha;
import com.ticketflow.util.StringUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 验证码校验器：注册与登录共用同一套规则。
 * <p>
 * 这个流程有三个容易写错的地方，集中在这里实现：
 * <ol>
 *   <li><b>先看凭据是否存在</b>：{@code captchaId} 是服务端下发的，没有它就不该往下走
 *       （否则等于允许客户端自带一个"免校验"标记）；</li>
 *   <li><b>是否需要验证由服务端判定</b>：{@code verify_captcha_id} 的值来自
 *       {@code checkNeedCaptcha.lua}（强制开关 / 失败次数阈值），客户端无法影响；</li>
 *   <li><b>凭据必须在事务提交后才销毁</b>：Redis 不参与 DB 事务，
 *       主表插入失败回滚时凭据已被烧掉，用户重试必须重新取验证码。</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CaptchaVerifier {

    private final CaptchaService captchaService;
    private final RedisCache redisCache;

    /**
     * 校验验证码（若服务端判定需要），并在事务提交后销毁一次性凭据。
     *
     * @param captchaId          服务端下发的凭据 id
     * @param captchaVerification 滑块二次校验票据
     * @throws TicketFlowFrameException 验证码凭据不存在（{@code VERIFY_CAPTCHA_ID_NOT_EXIST}）、需要验证但票据为空（{@code VERIFY_CAPTCHA_EMPTY}）或滑块校验失败（映射为统一业务码）
     */
    public void verify(String captchaId, String captchaVerification) {
        String verifyCaptcha = StringUtil.isEmpty(captchaId)
                ? null
                : redisCache.get(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.VERIFY_CAPTCHA_ID, captchaId), String.class);
        if (StringUtil.isEmpty(verifyCaptcha)) {
            throw new TicketFlowFrameException(BaseCode.VERIFY_CAPTCHA_ID_NOT_EXIST);
        }
        if (VerifyCaptcha.YES.getValue().equals(verifyCaptcha)) {
            if (StringUtil.isEmpty(captchaVerification)) {
                throw new TicketFlowFrameException(BaseCode.VERIFY_CAPTCHA_EMPTY);
            }
            CaptchaVO captchaVO = new CaptchaVO();
            captchaVO.setCaptchaVerification(captchaVerification);
            ResponseModel responseModel = captchaService.verification(captchaVO);
            if (!responseModel.isSuccess()) {
                // 验证码框架的应答码是字符串（6110/6111/6112/6113），映射到本项目统一的 BaseCode，
                // 不让框架内部码泄漏给前端。
                throw new TicketFlowFrameException(toBaseCode(responseModel.getRepCode()));
            }
        }
        deleteCaptchaAfterCommit(captchaId);
    }

    /**
     * 事务提交后再销毁验证码凭据（一次性消费），杜绝重放。
     * <p>
     * 事务外（无同步活动）时立即删除；事务内注册 afterCommit 回调。
     */
    private void deleteCaptchaAfterCommit(String captchaId) {
        if (StringUtil.isEmpty(captchaId)) {
            return;
        }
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
     * 未识别的码按"校验失败"处理。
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
}
