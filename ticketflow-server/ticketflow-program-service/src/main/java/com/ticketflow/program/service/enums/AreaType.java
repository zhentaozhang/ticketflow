package com.ticketflow.program.service.enums;

/**
 * 地区层级类型。定义行政区划的层级：省、市。
 */
public enum AreaType {

    /** 省 */
    PROVINCE(1),

    /** 市 */
    MUNICIPALITIES(2);

    private final Integer code;

    AreaType(Integer code) {
        this.code = code;
    }

    public Integer getCode() {
        return code;
    }
}
