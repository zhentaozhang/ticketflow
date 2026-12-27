package com.ticketflow.user.service;

import com.ticketflow.captcha.model.common.ResponseModel;
import lombok.RequiredArgsConstructor;
import com.ticketflow.captcha.model.vo.CaptchaVO;
import com.ticketflow.captcha.service.CaptchaService;
import com.ticketflow.user.config.UserCaptchaConfig;
import com.ticketflow.idgenerator.UidGenerator;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.user.cache.operate.CheckNeedCaptchaOperate;
import com.ticketflow.threadlocal.RequestIdentity;
import com.ticketflow.user.vo.CheckNeedCaptchaDataVo;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 验证码判断服务——根据用户操作频率决定是否弹出滑块验证码。
 * <p>
 * 基于 Lua 脚本（CheckNeedCaptchaOperate）在 Redis 中统计
 * 单位时间内的操作次数，超过阈值时要求验证码
 */
@Service
@RequiredArgsConstructor
public class UserCaptchaService {

    private final CaptchaService captchaService;
    private final UidGenerator uidGenerator;
    private final CheckNeedCaptchaOperate checkNeedCaptchaOperate;
    private final UserCaptchaConfig userCaptchaConfig;

    /**
     * 判断本次请求是否需要验证码，并下发本次专用的 captchaId。
     * <p>
     * 计数维度按身份降级：已登录按用户（{@code :u:userId}），未登录退回渠道 code
     * （{@code :c:code}，缺失则是 {@code default}）——匿名请求没有稳定身份，只能按渠道聚合，
     * 代价是同渠道匿名请求共用一个计数窗口。
     * 返回的 captchaId 既是本次生成的验证标记 key，也是前端后续提交校验时定位该标记的凭据。
     */
    public CheckNeedCaptchaDataVo checkNeedCaptcha() {
        long currentTimeMillis = System.currentTimeMillis();
        long id = uidGenerator.getUid();
        Long currentUserId = RequestIdentity.getUserId();
        String scopeSuffix = currentUserId != null
                ? (":u:" + currentUserId)
                : (":c:" + (RequestIdentity.getCode() != null ? RequestIdentity.getCode() : "default"));
        List<String> keys = new ArrayList<>();
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.COUNTER_COUNT).getRelKey() + scopeSuffix);
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.COUNTER_TIMESTAMP).getRelKey() + scopeSuffix);
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.VERIFY_CAPTCHA_ID, id).getRelKey());
        String[] data = new String[4];
        data[0] = String.valueOf(userCaptchaConfig.getVerifyCaptchaThreshold());
        data[1] = String.valueOf(currentTimeMillis);
        data[2] = String.valueOf(userCaptchaConfig.getVerifyCaptchaIdExpireTime());
        data[3] = String.valueOf(userCaptchaConfig.getAlwaysVerify());
        Boolean result = checkNeedCaptchaOperate.checkNeedCaptchaOperate(keys, data);
        CheckNeedCaptchaDataVo checkNeedCaptchaDataVo = new CheckNeedCaptchaDataVo();
        checkNeedCaptchaDataVo.setCaptchaId(id);
        checkNeedCaptchaDataVo.setVerifyCaptcha(result);
        return checkNeedCaptchaDataVo;
    }

    /**
     * 生成滑块验证码（委托 {@code blockPuzzle} 实现）。
     */
    public ResponseModel getCaptcha(CaptchaVO captchaVO) {
        return captchaService.get(captchaVO);
    }

    /**
     * 校验滑块验证码（一次性消费，通过后返回二次校验凭据）。
     */
    public ResponseModel verifyCaptcha(final CaptchaVO captchaVO) {
        return captchaService.check(captchaVO);
    }
}