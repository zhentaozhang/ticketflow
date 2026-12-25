package com.ticketflow.redisson.parser;

import org.springframework.core.DefaultParameterNameDiscoverer;

/**
 * 参数名发现器——基于 Spring DefaultParameterNameDiscoverer（配合编译参数 -parameters 使用标准反射获取参数名）。
 */
public class ExtendedParameterNameDiscoverer extends DefaultParameterNameDiscoverer {

    public ExtendedParameterNameDiscoverer() {
        super();
    }
}
