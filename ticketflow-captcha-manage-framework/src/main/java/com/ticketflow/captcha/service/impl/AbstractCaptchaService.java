package com.ticketflow.captcha.service.impl;

import com.ticketflow.captcha.model.common.RepCodeEnum;
import com.ticketflow.captcha.model.common.ResponseModel;
import com.ticketflow.captcha.model.vo.CaptchaVO;
import com.ticketflow.captcha.service.CaptchaCacheService;
import com.ticketflow.captcha.service.CaptchaService;
import com.ticketflow.captcha.util.AesUtil;
import com.ticketflow.captcha.util.StringUtils;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.core.SpringUtil;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;

import java.awt.Font;
import java.awt.FontFormatException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 验证码抽象服务：只保留滑块验证码共用的字体、缓存与二次校验逻辑。
 */
public abstract class AbstractCaptchaService implements CaptchaService {

    protected final Logger logger = LoggerFactory.getLogger(getClass());

    protected static final String IMAGE_TYPE_PNG = "png";

    protected static final int HAN_ZI_SIZE = 25;

    /*
     * 两类 key 的模板已收进 RedisKeyManage（CAPTCHA_CHECK / CAPTCHA_SECOND）：
     * 以前这里是裸串 "RUNNING:CAPTCHA:%s"，绕过了 RedisKeyBuild 的环境前缀，
     * 本地/测试/生产共用一个 Redis 时 captcha 凭据会跨环境命中。
     */

    protected static final long EXPIRE_SIN_SECONDS = 2 * 60L;

    protected static final long EXPIRE_SIN_THREE = 3 * 60L;

    protected static final String TTF = ".ttf";

    protected static final String TTC = ".ttc";

    @Value("${aj.captcha.water-mark:我的水印}")
    protected String waterMark = "我的水印";

    @Value("${aj.captcha.slip-offset:5}")
    protected String slipOffset = "5";

    @Value("${aj.captcha.aes-status:true}")
    protected Boolean captchaAesStatus = true;

    @Value("${aj.captcha.interference-options:0}")
    protected int captchaInterferenceOptions = 0;

    @Value("${aj.captcha.water-font:WenQuanZhengHei.ttf}")
    protected String waterMarkFontStr = "WenQuanZhengHei.ttf";

    @Autowired
    @Qualifier("AjCaptchaCacheService")
    protected CaptchaCacheService cacheService;

    /**
     * 水印字体
     */
    protected Font waterMarkFont;

    @PostConstruct
    public void initConfig() {
        loadWaterMarkFont();
    }

    @Override
    public ResponseModel verification(CaptchaVO captchaVO) {
        if (captchaVO == null) {
            return RepCodeEnum.NULL_ERROR.parseError("captchaVO");
        }
        if (StringUtils.isEmpty(captchaVO.getCaptchaVerification())) {
            return RepCodeEnum.NULL_ERROR.parseError("captchaVerification");
        }
        try {
            String codeKey = secondKey(captchaVO.getCaptchaVerification());
            String stored = cacheService.get(codeKey);
            if (StringUtils.isEmpty(stored)) {
                return ResponseModel.errorMsg(RepCodeEnum.API_CAPTCHA_INVALID);
            }
            // 二次校验取值后，即刻失效（先取值再删除，保证一次性语义不被并发绕过）
            cacheService.delete(codeKey);
            // 绑定业务主体：只判"key 存在"时，任何拿到 captchaVerification 的第三方
            // 都能在 3 分钟内复用这张通行证（它不绑账号、也不绑业务）。
            //
            // 兼容性：凭据值只有在 check 阶段调用方**确实带了** captchaId 时才带 "captchaId|" 前缀。
            // 前缀存在就必须匹配；不存在则按旧凭据放行（前端目前 check 只传 token/pointJson，
            // 此时无法绑定主体，硬拦会把正常注册全挡掉）。这条分支是"一旦客户端补上 captchaId 就自动生效"。
            int separator = stored.indexOf('|');
            if (separator > 0) {
                String boundCaptchaId = stored.substring(0, separator);
                if (StringUtils.isEmpty(captchaVO.getCaptchaId())
                        || !boundCaptchaId.equals(captchaVO.getCaptchaId())) {
                    logger.warn("验证码凭据与业务主体不匹配 captchaId : {}", captchaVO.getCaptchaId());
                    return ResponseModel.errorMsg(RepCodeEnum.API_CAPTCHA_INVALID);
                }
            }
        } catch (Exception e) {
            logger.error("验证码坐标解析失败", e);
            return ResponseModel.errorMsg(e.getMessage());
        }
        return ResponseModel.success();
    }

    /**
     * check 阶段坐标 key（带环境前缀，走统一的 key 注册表）。
     */
    protected static String checkKey(String token) {
        return envKey(String.format(RedisKeyManage.CAPTCHA_CHECK.getKey(), token));
    }

    /**
     * 二次校验 key（带环境前缀，走统一的 key 注册表）。
     */
    protected static String secondKey(String verification) {
        return envKey(String.format(RedisKeyManage.CAPTCHA_SECOND.getKey(), verification));
    }

    /**
     * 加环境前缀：本模块不能依赖 redis-tool-framework（它把 logback/actuator 一整套带进来），
     * 所以直接复用 common 里的前缀来源，语义与 RedisKeyBuild 完全一致。
     */
    private static String envKey(String rawKey) {
        return SpringUtil.getPrefixDistinctionName() + "-" + rawKey;
    }

    protected static String decrypt(String pointJson, String key) throws Exception {
        return AesUtil.aesDecrypt(pointJson, key);
    }

    /**
     * 加载 resources 下的字体；加载失败时回退系统默认字体。
     */
    private void loadWaterMarkFont() {
        String fontName = waterMarkFontStr.toLowerCase();
        boolean isFontFile = fontName.endsWith(TTF) || fontName.endsWith(TTC) || fontName.endsWith(".otf");
        if (!isFontFile) {
            this.waterMarkFont = new Font(waterMarkFontStr, Font.BOLD, HAN_ZI_SIZE / 2);
            return;
        }
        // 只捕 Font.createFont 真正声明的两类异常；原先 catch (Exception) 会把
        // 配置拼错、NPE 这类编程错误一起吞成「字体加载失败」，掩盖问题。
        try (InputStream fontStream = getClass().getResourceAsStream("/fonts/" + waterMarkFontStr)) {
            if (fontStream == null) {
                logger.warn("font file not found: classpath:/fonts/{}, use default font", waterMarkFontStr);
                this.waterMarkFont = new Font(Font.SANS_SERIF, Font.BOLD, HAN_ZI_SIZE / 2);
                return;
            }
            this.waterMarkFont = Font.createFont(Font.TRUETYPE_FONT, fontStream)
                    .deriveFont(Font.BOLD, HAN_ZI_SIZE / 2);
        } catch (IOException | FontFormatException e) {
            logger.warn("load font fail: {}, use default font", waterMarkFontStr, e);
            this.waterMarkFont = new Font(Font.SANS_SERIF, Font.BOLD, HAN_ZI_SIZE / 2);
        }
    }

    protected static int getEnOrChLength(String s) {
        int enCount = 0;
        int chCount = 0;
        for (int i = 0; i < s.length(); i++) {
            int length = String.valueOf(s.charAt(i)).getBytes(StandardCharsets.UTF_8).length;
            if (length > 1) {
                chCount++;
            } else {
                enCount++;
            }
        }
        int chOffset = (HAN_ZI_SIZE / 2) * chCount + 5;
        int enOffset = enCount * 8;
        return chOffset + enOffset;
    }
}