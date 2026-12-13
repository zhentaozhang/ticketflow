package com.ticketflow.pay.alipay;

import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.AlipayConfig;
import com.alipay.api.AlipayConstants;
import com.alipay.api.DefaultAlipayClient;
import com.ticketflow.pay.PayStrategyContext;
import com.ticketflow.pay.PayStrategyHandler;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.util.List;

/**
 * 支付自动配置。初始化支付宝客户端和支付策略处理器。
 */

@EnableConfigurationProperties(AlipayProperties.class)
public class PayAutoConfig {

    @Bean
    public AlipayClient alipayClient(AlipayProperties aliPayProperties) throws AlipayApiException {
        AlipayConfig alipayConfig = new AlipayConfig();
        alipayConfig.setServerUrl(aliPayProperties.getGatewayUrl());
        alipayConfig.setAppId(aliPayProperties.getAppId());
        alipayConfig.setPrivateKey(aliPayProperties.getMerchantPrivateKey());
        alipayConfig.setFormat(AlipayConstants.FORMAT_JSON);
        alipayConfig.setCharset(AlipayConstants.CHARSET_UTF8);
        alipayConfig.setAlipayPublicKey(aliPayProperties.getAlipayPublicKey());
        alipayConfig.setSignType(AlipayConstants.SIGN_TYPE_RSA2);
        alipayConfig.setConnectTimeout(aliPayProperties.getConnectTimeout());
        alipayConfig.setReadTimeout(aliPayProperties.getReadTimeout());
        return new DefaultAlipayClient(alipayConfig);
    }

    @Bean
    public PayStrategyContext payStrategyContext(List<PayStrategyHandler> payStrategyHandlers) {
        return new PayStrategyContext(payStrategyHandlers);
    }

    @Bean
    public AlipayStrategyHandler alipayCall(AlipayClient alipayClient, AlipayProperties aliPayProperties) {
        return new AlipayStrategyHandler(alipayClient, aliPayProperties);
    }
}
