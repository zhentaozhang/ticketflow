package com.ticketflow.captcha.service;

import com.ticketflow.captcha.model.common.RepCodeEnum;
import com.ticketflow.captcha.model.common.ResponseModel;
import com.ticketflow.captcha.model.vo.CaptchaVO;
import com.ticketflow.captcha.model.vo.PointVO;
import com.ticketflow.captcha.util.AesUtil;
import com.ticketflow.captcha.util.ImageUtils;
import com.alibaba.fastjson.JSON;
import com.ticketflow.captcha.util.StringUtils;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static com.ticketflow.captcha.constant.CaptchaConstant.FIVE;
import static com.ticketflow.captcha.constant.CaptchaConstant.THREE;
import static com.ticketflow.captcha.constant.CaptchaConstant.TWO;

/**
 * 滑块验证码实现。生成拼图滑块并校验用户拖动轨迹。
 * 用户需将滑块拖动到目标位置以完成验证。
 */
@Component("blockPuzzle")
public class BlockPuzzleCaptchaService extends AbstractCaptchaService {

    /**
     * 生成滑块验证码：随机选底图与滑块模板、抠图并加水印，返回底图与滑块图的 Base64。
     * <p>
     * 底图/模板未初始化或切图失败时返回对应错误码，不抛异常。
     */
    @Override
    public ResponseModel get(CaptchaVO captchaVO) {
        BufferedImage originalImage = ImageUtils.getOriginal();
        if (null == originalImage) {
            logger.error("滑动底图未初始化成功，请检查路径");
            return ResponseModel.errorMsg(RepCodeEnum.API_CAPTCHA_BASEMAP_NULL);
        }
        Graphics backgroundGraphics = originalImage.getGraphics();
        int width = originalImage.getWidth();
        int height = originalImage.getHeight();
        backgroundGraphics.setFont(waterMarkFont);
        backgroundGraphics.setColor(Color.white);
        backgroundGraphics.drawString(waterMark, width - getEnOrChLength(waterMark), height - (HAN_ZI_SIZE / 2) + 7);

        String jigsawImageBase64 = ImageUtils.getslidingBlock();
        BufferedImage jigsawImage = ImageUtils.getBase64StrToImage(jigsawImageBase64);
        if (null == jigsawImage) {
            logger.error("滑动底图未初始化成功，请检查路径");
            return ResponseModel.errorMsg(RepCodeEnum.API_CAPTCHA_BASEMAP_NULL);
        }
        CaptchaVO captcha = pictureTemplatesCut(originalImage, jigsawImage, jigsawImageBase64);
        if (captcha == null
                || StringUtils.isBlank(captcha.getJigsawImageBase64())
                || StringUtils.isBlank(captcha.getOriginalImageBase64())) {
            return ResponseModel.errorMsg(RepCodeEnum.API_CAPTCHA_ERROR);
        }
        return ResponseModel.successData(captcha);
    }

    /**
     * 校验滑块坐标：一次性消费验证码缓存，解密用户坐标后与答案比对
     * （x 允许 {@code slipOffset} 容差、y 必须完全一致），通过后签发一次性验证凭据并缓存 3 分钟。
     */
    @Override
    public ResponseModel check(CaptchaVO captchaVO) {
        // 不要写 String.format(checkKey(token))：checkKey 内部已按模板填过 token，
        // 外层再 format 一次会把客户端可控的 token 当成格式串，token 含 % 直接 500。
        String codeKey = checkKey(captchaVO.getToken());
        if (!cacheService.exists(codeKey)) {
            return ResponseModel.errorMsg(RepCodeEnum.API_CAPTCHA_INVALID);
        }
        String s = cacheService.get(codeKey);
        // 验证码只用一次，即刻失效
        cacheService.delete(codeKey);
        PointVO point;
        PointVO point1;
        String pointJson;
        try {
            point = JSON.parseObject(s, PointVO.class);
                pointJson = decrypt(captchaVO.getPointJson(), point.getSecretKey());
            point1 = JSON.parseObject(pointJson, PointVO.class);
        } catch (Exception e) {
            logger.error("验证码坐标解析失败", e);
            return ResponseModel.errorMsg(e.getMessage());
        }
        if (point.getX() - Integer.parseInt(slipOffset) > point1.getX()
                || point1.getX() > point.getX() + Integer.parseInt(slipOffset)
                || point.getY() != point1.getY()) {
            return ResponseModel.errorMsg(RepCodeEnum.API_CAPTCHA_COORDINATE_ERROR);
        }
        String secretKey = point.getSecretKey();
        String value;
        try {
            value = AesUtil.aesEncrypt(captchaVO.getToken().concat("---").concat(pointJson), secretKey);
        } catch (Exception e) {
            logger.error("AES加密失败", e);
            return ResponseModel.errorMsg(e.getMessage());
        }
        String secondKey = secondKey(value);
        // 只写 token：本接口的入参就是前端 VerifySlide.vue 发的 {captchaType, pointJson, token}，
        // 里面没有 captchaId，硬拼前缀只会得到一段永远为假的绑定（见寄存器注释）。
        // 「凭据不绑主体」问题在当前入参下无法解决 —— 需要服务端在 check 阶段自行签发一次性凭据 id，
        // 而不是借用前端字段。
        cacheService.set(secondKey, captchaVO.getToken(), EXPIRE_SIN_THREE);
        captchaVO.setResult(true);
        captchaVO.setCaptchaVerification(value);
        return ResponseModel.successData(captchaVO);
    }

    /**
     * 根据模板切图
     */
    public CaptchaVO pictureTemplatesCut(BufferedImage originalImage, BufferedImage jigsawImage, String jigsawImageBase64) {
        try {
            CaptchaVO dataVO = new CaptchaVO();

            int originalWidth = originalImage.getWidth();
            int originalHeight = originalImage.getHeight();
            int jigsawWidth = jigsawImage.getWidth();
            int jigsawHeight = jigsawImage.getHeight();

                PointVO point = generateJigsawPoint(originalWidth, originalHeight, jigsawWidth, jigsawHeight);
            int x = point.getX();

                BufferedImage newJigsawImage = new BufferedImage(jigsawWidth, jigsawHeight, jigsawImage.getType());
            Graphics2D graphics = newJigsawImage.createGraphics();

            int bold = 5;
            // 如果需要生成RGB格式，需要做如下配置,Transparency 设置透明
            newJigsawImage = graphics.getDeviceConfiguration().createCompatibleImage(jigsawWidth, jigsawHeight, Transparency.TRANSLUCENT);
            // 新建的图像根据模板颜色赋值,源图生成遮罩
            cutByTemplate(originalImage, jigsawImage, newJigsawImage, x);

            extracted(originalImage, jigsawImageBase64, originalWidth, jigsawWidth, x);

            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setStroke(new BasicStroke(bold, BasicStroke.CAP_BUTT, BasicStroke.JOIN_BEVEL));
            graphics.drawImage(newJigsawImage, 0, 0, null);
            graphics.dispose();
                ByteArrayOutputStream os = new ByteArrayOutputStream();
                ImageIO.write(newJigsawImage, IMAGE_TYPE_PNG, os);
            byte[] jigsawImages = os.toByteArray();
                ByteArrayOutputStream oriImagesOs = new ByteArrayOutputStream();
                ImageIO.write(originalImage, IMAGE_TYPE_PNG, oriImagesOs);
            byte[] oriCopyImages = oriImagesOs.toByteArray();
            Base64.Encoder encoder = Base64.getEncoder();
            dataVO.setOriginalImageBase64(encoder.encodeToString(oriCopyImages).replaceAll("\r|\n", ""));
            // point信息不传到前端，只做后端check校验
            dataVO.setJigsawImageBase64(encoder.encodeToString(jigsawImages).replaceAll("\r|\n", ""));
            dataVO.setToken(UUID.randomUUID().toString().replace("-", ""));
            dataVO.setSecretKey(point.getSecretKey());

            String codeKey = checkKey(dataVO.getToken());
            cacheService.set(codeKey, JSON.toJSONString(point), EXPIRE_SIN_SECONDS);
            logger.debug("token：{},point:{}", dataVO.getToken(), JSON.toJSONString(point));
            return dataVO;
        } catch (Exception e) {
            logger.error("pictureTemplatesCut error", e);
            return null;
        }
    }

    private void extracted(final BufferedImage originalImage, final String jigsawImageBase64, final int originalWidth, final int jigsawWidth, final int x) {
        if (captchaInterferenceOptions > 0) {
            int position = 0;
            if (originalWidth - x - FIVE > jigsawWidth * TWO) {
                    position = ThreadLocalRandom.current().nextInt(x + jigsawWidth + 5, originalWidth - jigsawWidth);
            } else {
                    position = ThreadLocalRandom.current().nextInt(100, x - jigsawWidth - 5);
            }
            while (true) {
                String s = ImageUtils.getslidingBlock();
                if (!jigsawImageBase64.equals(s)) {
                    interferenceByTemplate(originalImage, Objects.requireNonNull(ImageUtils.getBase64StrToImage(s)), position);
                    break;
                }
            }
        }
        if (captchaInterferenceOptions > 1) {
            while (true) {
                String s = ImageUtils.getslidingBlock();
                if (!jigsawImageBase64.equals(s)) {
                    Integer randomInt = ThreadLocalRandom.current().nextInt(jigsawWidth, 100 - jigsawWidth);
                    interferenceByTemplate(originalImage, Objects.requireNonNull(ImageUtils.getBase64StrToImage(s)),
                            randomInt);
                    break;
                }
            }
        }
    }

    /**
     * 随机生成拼图坐标
     *
     * @param originalWidth  originalWidth
     * @param originalHeight originalHeight
     * @param jigsawWidth    jigsawWidth
     * @param jigsawHeight   jigsawHeight
     * @return PointVO
     */
    private PointVO generateJigsawPoint(int originalWidth, int originalHeight, int jigsawWidth, int jigsawHeight) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int widthDifference = originalWidth - jigsawWidth;
        int heightDifference = originalHeight - jigsawHeight;
        int x, y;
        if (widthDifference <= 0) {
            x = 5;
        } else {
            x = random.nextInt(originalWidth - jigsawWidth - 100) + 100;
        }
        if (heightDifference <= 0) {
            y = 5;
        } else {
            y = random.nextInt(originalHeight - jigsawHeight) + 5;
        }
        String key = null;
        if (captchaAesStatus) {
            key = AesUtil.getKey();
        }
        return new PointVO(x, y, key);
    }

    /**
     * @param oriImage      原图
     * @param templateImage 模板图
     * @param newImage      新抠出的小图
     * @param x             随机扣取坐标X
     */
    private static void cutByTemplate(BufferedImage oriImage, BufferedImage templateImage, BufferedImage newImage, int x) {
        // 临时数组遍历用于高斯模糊存周边像素值
        int[][] martrix = new int[3][3];
        int[] values = new int[9];

        int xLength = templateImage.getWidth();
        int yLength = templateImage.getHeight();
        for (int i = 0; i < xLength; i++) {
            for (int j = 0; j < yLength; j++) {
                // 如果模板图像当前像素点不是透明色 copy源文件信息到目标图片中
                int rgb = templateImage.getRGB(i, j);
                if (rgb < 0) {
                    newImage.setRGB(i, j, oriImage.getRGB(x + i, j));

                    // 抠图区域高斯模糊
                    readPixel(oriImage, x + i, j, values);
                    fillMatrix(martrix, values);
                    oriImage.setRGB(x + i, j, avgMatrix(martrix));
                }

                if (i == (xLength - 1) || j == (yLength - 1)) {
                    continue;
                }
                int rightRgb = templateImage.getRGB(i + 1, j);
                int downRgb = templateImage.getRGB(i, j + 1);
                // 描边处理，取带像素和无像素的界点，判断该点是不是临界轮廓点，如果是设置该坐标像素是白色
                if (case1(rgb, rightRgb) || case2(rgb, rightRgb) || case3(rgb, downRgb) || case4(rgb, downRgb)) {
                    newImage.setRGB(i, j, Color.white.getRGB());
                    oriImage.setRGB(x + i, j, Color.white.getRGB());
                }
            }
        }

    }

    /**
     * 模板边缘判定：当前像素不透明（rgb≥0）且右侧像素透明（rightRgb&lt;0）。
     */
    public static boolean case1(int rgb, int rightRgb) {
        return rgb >= 0 && rightRgb < 0;
    }

    /**
     * 模板边缘判定：当前像素透明且右侧像素不透明（case1 的反向）。
     */
    public static boolean case2(int rgb, int rightRgb) {
        return rgb < 0 && rightRgb >= 0;
    }

    /**
     * 模板边缘判定：当前像素不透明且下方像素透明。
     */
    public static boolean case3(int rgb, int downRgb) {
        return rgb >= 0 && downRgb < 0;
    }

    /**
     * 模板边缘判定：当前像素透明且下方像素不透明（case3 的反向）。
     */
    public static boolean case4(int rgb, int downRgb) {
        return rgb < 0 && downRgb >= 0;
    }

    /**
     * 干扰抠图处理
     *
     * @param oriImage      原图
     * @param templateImage 模板图
     * @param x             随机扣取坐标X
     */
    private static void interferenceByTemplate(BufferedImage oriImage, BufferedImage templateImage, int x) {
        // 临时数组遍历用于高斯模糊存周边像素值
        int[][] martrix = new int[3][3];
        int[] values = new int[9];

        int xLength = templateImage.getWidth();
        int yLength = templateImage.getHeight();
        for (int i = 0; i < xLength; i++) {
            for (int j = 0; j < yLength; j++) {
                // 如果模板图像当前像素点不是透明色 copy源文件信息到目标图片中
                int rgb = templateImage.getRGB(i, j);
                if (rgb < 0) {
                    // 抠图区域高斯模糊
                    readPixel(oriImage, x + i, j, values);
                    fillMatrix(martrix, values);
                    oriImage.setRGB(x + i, j, avgMatrix(martrix));
                }
                if (i == (xLength - 1) || j == (yLength - 1)) {
                    continue;
                }
                int rightRgb = templateImage.getRGB(i + 1, j);
                int downRgb = templateImage.getRGB(i, j + 1);
                // 描边处理，取带像素和无像素的界点，判断该点是不是临界轮廓点，如果是设置该坐标像素是白色
                if (case1(rgb, rightRgb) || case2(rgb, rightRgb) || case3(rgb, downRgb) || case4(rgb, downRgb)) {
                    oriImage.setRGB(x + i, j, Color.white.getRGB());
                }
            }
        }

    }

    private static void readPixel(BufferedImage img, int x, int y, int[] pixels) {
        int xStart = x - 1;
        int yStart = y - 1;
        int current = 0;
        for (int i = xStart; i < THREE + xStart; i++) {
            for (int j = yStart; j < THREE + yStart; j++) {
                int tx = i;
                if (tx < 0) {
                    tx = -tx;

                } else if (tx >= img.getWidth()) {
                    tx = x;
                }
                int ty = j;
                if (ty < 0) {
                    ty = -ty;
                } else if (ty >= img.getHeight()) {
                    ty = y;
                }
                pixels[current++] = img.getRGB(tx, ty);

            }
        }
    }

    private static void fillMatrix(int[][] matrix, int[] values) {
        int filled = 0;
        for (int[] x : matrix) {
            for (int j = 0; j < x.length; j++) {
                x[j] = values[filled++];
            }
        }
    }

    private static int avgMatrix(int[][] matrix) {
        int r = 0;
        int g = 0;
        int b = 0;
        for (int[] x : matrix) {
            for (int j = 0; j < x.length; j++) {
                if (j == 1) {
                    continue;
                }
                Color c = new Color(x[j]);
                r += c.getRed();
                g += c.getGreen();
                b += c.getBlue();
            }
        }
        return new Color(r / 8, g / 8, b / 8).getRGB();
    }

}