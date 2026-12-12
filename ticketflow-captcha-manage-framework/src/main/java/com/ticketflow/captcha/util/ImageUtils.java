/*
 *Copyright © 2018 anji-plus
 *安吉加加信息技术有限公司
 *http://www.anji-plus.com
 *All rights reserved.
 */
package com.ticketflow.captcha.util;

import com.ticketflow.captcha.model.common.CaptchaBaseMapEnum;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.nio.file.Files;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 图片操作工具类。提供验证码图片的裁剪、拼接、模糊等图形处理功能。
 **/
public class ImageUtils {
    private static final Logger logger = LoggerFactory.getLogger(ImageUtils.class);
    /**
     * 滑块底图
     * */
    private static final Map<String, String> ORIGINAL_CACHE_MAP = new ConcurrentHashMap<>();
    
    /**
     * 滑块
     * */
    private static final Map<String, String> SLIDING_BLOCK_CACHE_MAP = new ConcurrentHashMap<>();
    
    private static final Map<String, String[]> FILE_NAME_MAP = new ConcurrentHashMap<>();
    
    private static final Integer SIX = 6;

    public static void cacheImage(String captchaOriginalPathJigsaw) {
        //滑动拼图
        if (StringUtils.isBlank(captchaOriginalPathJigsaw)) {
            ORIGINAL_CACHE_MAP.putAll(getResourcesImagesFile("defaultImages/jigsaw/original"));
            SLIDING_BLOCK_CACHE_MAP.putAll(getResourcesImagesFile("defaultImages/jigsaw/slidingBlock"));
        } else {
            ORIGINAL_CACHE_MAP.putAll(getImagesFile(captchaOriginalPathJigsaw + File.separator + "original"));
            SLIDING_BLOCK_CACHE_MAP.putAll(getImagesFile(captchaOriginalPathJigsaw + File.separator + "slidingBlock"));
        }

        FILE_NAME_MAP.put(CaptchaBaseMapEnum.ORIGINAL.getCodeValue(), ORIGINAL_CACHE_MAP.keySet().toArray(new String[0]));
        FILE_NAME_MAP.put(CaptchaBaseMapEnum.SLIDING_BLOCK.getCodeValue(), SLIDING_BLOCK_CACHE_MAP.keySet().toArray(new String[0]));
        logger.info("初始化底图:{}", com.alibaba.fastjson.JSON.toJSONString(FILE_NAME_MAP));
    }

    /**
     * 底图池是否为空。空池意味着每次 get 都会返回 API_CAPTCHA_BASEMAP_NULL，
     * 而服务本身"启动成功、健康检查通过" —— 这种状态下所有人注册/登录都过不去验证码。
     */
    public static boolean hasAnyImage() {
        String[] original = FILE_NAME_MAP.get(CaptchaBaseMapEnum.ORIGINAL.getCodeValue());
        String[] sliding = FILE_NAME_MAP.get(CaptchaBaseMapEnum.SLIDING_BLOCK.getCodeValue());
        return original != null && original.length > 0
                && sliding != null && sliding.length > 0;
    }

    public static BufferedImage getOriginal() {
        String[] strings = FILE_NAME_MAP.get(CaptchaBaseMapEnum.ORIGINAL.getCodeValue());
        if (null == strings || strings.length == 0) {
            return null;
        }
        Integer randomInt = ThreadLocalRandom.current().nextInt(strings.length);
        String s = ORIGINAL_CACHE_MAP.get(strings[randomInt]);
        return getBase64StrToImage(s);
    }

    public static String getslidingBlock() {
        String[] strings = FILE_NAME_MAP.get(CaptchaBaseMapEnum.SLIDING_BLOCK.getCodeValue());
        if (null == strings || strings.length == 0) {
            return null;
        }
        Integer randomInt = ThreadLocalRandom.current().nextInt(strings.length);
        String s = SLIDING_BLOCK_CACHE_MAP.get(strings[randomInt]);
        return s;
    }

    /**
     * 图片转base64 字符串
     *
     * @param templateImage
     * @return
     */
    /**
     * base64 字符串转图片
     *
     * @param base64String
     * @return
     */
    public static BufferedImage getBase64StrToImage(String base64String) {
        try {
            Base64.Decoder decoder = Base64.getDecoder();
            byte[] bytes = decoder.decode(base64String);
            ByteArrayInputStream inputStream = new ByteArrayInputStream(bytes);
            return ImageIO.read(inputStream);
        } catch (IOException e) {
            e.printStackTrace();
        }
        return null;
    }


    private static Map<String, String> getResourcesImagesFile(String path) {
        //默认提供六张底图
        Map<String, String> imgMap = new HashMap<>(64);
        ClassLoader classLoader = ImageUtils.class.getClassLoader();
        for (int i = 1; i <= SIX; i++) {
            InputStream resourceAsStream = classLoader.getResourceAsStream(path.concat("/").concat(String.valueOf(i).concat(".png")));
            byte[] bytes = new byte[0];
            try {
                bytes = resourceAsStream.readAllBytes();
            } catch (IOException e) {
                e.printStackTrace();
            }
            String string = bytes.length == 0 ? "" : Base64.getEncoder().encodeToString(bytes);
            String filename = String.valueOf(i).concat(".png");
            imgMap.put(filename, string);
        }
        return imgMap;
    }

    private static Map<String, String> getImagesFile(String path) {
        Map<String, String> imgMap = new HashMap<>(64);
        File file = new File(path);
        if (!file.exists()) {
            return new HashMap<>(64);
        }
        File[] files = file.listFiles();
        assert files != null;
        Arrays.stream(files).forEach(item -> {
            try {
                byte[] bytes = Files.readAllBytes(item.toPath());
                String string = bytes.length == 0 ? "" : Base64.getEncoder().encodeToString(bytes);
                imgMap.put(item.getName(), string);
            } catch (IOException e) {
                e.printStackTrace();
            }
        });
        return imgMap;
    }

}