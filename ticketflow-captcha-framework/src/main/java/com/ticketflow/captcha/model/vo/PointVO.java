package com.ticketflow.captcha.model.vo;

import lombok.Getter;
import lombok.Setter;

import java.util.Objects;

/**
 * 坐标 VO。记录滑块位置，用于校验用户操作轨迹。
 * <p>
 * 字段一律 private：它既是接口出参（JSON 序列化）又是入参（JSON.parseObject 反序列化），
 * 公开字段会让任何持有该对象的代码绕过 getter/setter 直接改写校验基准。
 */
@Getter
@Setter
public class PointVO {

    /** 坐标加密密钥（随验证码下发，用于加密 pointJson）。 */
    private String secretKey;

    /** 滑块横坐标。 */
    private int x;

    /** 滑块纵坐标。 */
    private int y;

    public PointVO(int x, int y, String secretKey) {
        this.secretKey = secretKey;
        this.x = x;
        this.y = y;
    }

    public PointVO() {
    }

    public PointVO(int x, int y) {
        this.x = x;
        this.y = y;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        PointVO pointVO = (PointVO) o;
        return x == pointVO.x && y == pointVO.y && Objects.equals(secretKey, pointVO.secretKey);
    }

    @Override
    public int hashCode() {
        return Objects.hash(secretKey, x, y);
    }
}