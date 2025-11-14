package com.ticketflow.captcha.service.impl;

import com.ticketflow.captcha.model.common.RepCodeEnum;
import com.ticketflow.captcha.model.common.ResponseModel;
import com.ticketflow.captcha.model.vo.CaptchaVO;
import com.ticketflow.captcha.service.CaptchaCacheService;
import com.ticketflow.captcha.service.CaptchaService;
import com.ticketflow.captcha.util.AesUtil;
import com.ticketflow.captcha.util.StringUtils;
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

    /**
     * check 校验坐标
     */
    protected static final String REDIS_CAPTCHA_KEY = "RUNNING:CAPTCHA:%s";

    /**
     * 后台二次校验坐标
     */
    protected static final String REDIS_SECOND_CAPTCHA_KEY = "RUNNING:CAPTCHA:second-%s";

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
            String codeKey = String.format(REDIS_SECOND_CAPTCHA_KEY, captchaVO.getCaptchaVerification());
            if (!cacheService.exists(codeKey)) {
                return ResponseModel.errorMsg(RepCodeEnum.API_CAPTCHA_INVALID);
            }
            // 二次校验取值后，即刻失效
            cacheService.delete(codeKey);
        } catch (Exception e) {
            logger.error("验证码坐标解析失败", e);
            return ResponseModel.errorMsg(e.getMessage());
        }
        return ResponseModel.success();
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