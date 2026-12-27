package com.ticketflow.pay;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.core.Ordered;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * 支付服务启动入口。
 * 对接支付宝 SDK，提供统一下单、异步回调通知、退款和交易查询能力
 */
@MapperScan({"com.ticketflow.pay.mapper"})
@EnableTransactionManagement(order = Ordered.LOWEST_PRECEDENCE)
@EnableScheduling
@EnableDiscoveryClient
@SpringBootApplication
public class PayApplication {

    /**
     * 支付服务启动入口。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        System.setProperty("nacos.logging.default.config.enabled", "false");
        SpringApplication.run(PayApplication.class, args);
    }

}
