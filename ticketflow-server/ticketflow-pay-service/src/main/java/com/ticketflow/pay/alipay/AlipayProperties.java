package com.ticketflow.pay.alipay;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 支付宝支付配置。读取 alipay.* 前缀的配置项，包含支付宝支付所需的密钥和应用参数。
 */
@Data
@ConfigurationProperties(prefix = AlipayProperties.PREFIX)
public class AlipayProperties {
    
    public static final String PREFIX = "alipay";
    
    /**
     * 应用ID
     * */
    private String appId;
    
    /**
     * 商户PID
     * */
    private String sellerId;
    
    /**
     * 支付宝网关
     * */
    private String gatewayUrl;
    
    /**
     * 商户私钥，您的PKCS8格式RSA2私钥
     * */
    private String merchantPrivateKey;
    
    /**
     * 支付宝公钥,查看地址：<a href="https://openhome.alipay.com/platform/keyManage.htm"/> 对应APPID下的支付宝公钥
     * */
    private String alipayPublicKey;

    /**
     * 连接超时（毫秒）。SDK 默认值偏大，渠道抖动时会把支付线程拖住。
     */
    private int connectTimeout = 5_000;

    /**
     * 读取超时（毫秒）。必须显式设置，否则网络半开时一次查单可以挂很久。
     */
    private int readTimeout = 15_000;
}
