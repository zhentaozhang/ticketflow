package com.ticketflow.gateway.service;

import com.alibaba.fastjson.JSONObject;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.jwt.TokenUtil;
import com.ticketflow.redis.session.UserSessionStore;
import com.ticketflow.util.StringUtil;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Token 解析与用户数据获取。
 * 流程：JWT 解码（TokenUtil.parseToken）→ 提取 userId → Redis 读取带签名的会话
 *        → 签名/归属校验通过才返回 UserVo，否则抛出 LOGIN_USER_NOT_EXIST
 *
 * Token 由 user-service 在登录时签发，会话存储在 user_login_{code}_{userId}。
 * 会话值本身带 HMAC 签名（{@link UserSessionStore}），因此「key 存在」不再等价于「登录态合法」：
 * 仅拿到 Redis 写权限、不知道签名密钥，也无法伪造一条可用会话。
 */

@Component
@RequiredArgsConstructor
public class TokenService {

    private final UserSessionStore userSessionStore;

    /** 会话本地短缓存：同一 token 1 秒内复用解析/验签结果，登出最迟 1 秒生效。 */
    private final Cache<String, GatewayUserVo> sessionLocalCache = Caffeine.newBuilder()
            .maximumSize(10000L)
            .expireAfterWrite(1, TimeUnit.SECONDS)
            .build();

    /**
     * 解析 JWT 并提取 userId。
     *
     * @param token       JWT
     * @param tokenSecret 渠道签名密钥
     * @return userId 字符串；token 无效或 payload 无 userId 返回 null
     */
    public String parseToken(String token,String tokenSecret){
        String userStr = TokenUtil.parseToken(token,tokenSecret);
        if (StringUtil.isNotEmpty(userStr)) {
            return JSONObject.parseObject(userStr).getString("userId");
        }
        return null;
    }

    /**
     * 获取登录用户：解析 token 得到 userId，再读取并校验带签名的会话（本地缓存 1 秒）。
     * <p>
     * 会话缺失、签名不匹配或 userId 非数字均抛 {@code LOGIN_USER_NOT_EXIST}。
     *
     * @param token       JWT
     * @param code        渠道 code
     * @param tokenSecret 渠道签名密钥
     * @return 网关用户信息
     * @throws TicketFlowFrameException 会话缺失、签名不匹配或 userId 非法（{@code LOGIN_USER_NOT_EXIST}）
     */
    public GatewayUserVo getUser(String token, String code, String tokenSecret) {
        String cacheKey = code + ":" + token;
        GatewayUserVo cached = sessionLocalCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }
        GatewayUserVo userVo = null;
        String userId = parseToken(token, tokenSecret);
        if (StringUtil.isNotEmpty(userId)) {
            Long userIdValue;
            try {
                userIdValue = Long.valueOf(userId);
            } catch (NumberFormatException e) {
                // token 里的 userId 非数字说明 token 被篡改或历史脏数据，按未登录处理
                throw new TicketFlowFrameException(BaseCode.LOGIN_USER_NOT_EXIST);
            }
            // 读取并校验会话签名，签名不合法时 loadPayload 返回 null
            userVo = userSessionStore.loadPayload(code, userIdValue, GatewayUserVo.class);
        }
        if (userVo == null) {
            throw new TicketFlowFrameException(BaseCode.LOGIN_USER_NOT_EXIST);
        }
        sessionLocalCache.put(cacheKey, userVo);
        return userVo;
    }
}
