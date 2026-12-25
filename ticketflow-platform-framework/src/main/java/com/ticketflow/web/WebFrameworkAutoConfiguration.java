package com.ticketflow.web;

import com.ticketflow.initialize.StartupTaskRunner;
import com.ticketflow.web.exception.DefaultExceptionHandler;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Import;

/**
 * Web 框架通用组件注册：全局异常处理与启动任务执行器。
 */
@AutoConfiguration
@Import({DefaultExceptionHandler.class, StartupTaskRunner.class})
public class WebFrameworkAutoConfiguration {
}
