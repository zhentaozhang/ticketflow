package com.ticketflow.user;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
/**
 * 用户服务启动入口。
 * 提供用户注册、登录、用户信息查询功能，
 * 被 program-service 和 order-service 通过 Feign 调用
 */
@MapperScan({"com.ticketflow.user.mapper"})
@EnableDiscoveryClient
@EnableFeignClients(basePackages = "com.ticketflow.contract.client")
@SpringBootApplication
public class UserApplication {

    /**
     * 用户服务启动入口。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        System.setProperty("nacos.logging.default.config.enabled","false");
        SpringApplication.run(UserApplication.class, args);
    }

}
