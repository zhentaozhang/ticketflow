package com.ticketflow.order.messaging.inbound;

import com.alibaba.fastjson.JSON;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.contract.dto.DelayOrderCancelMessageDto;
import com.ticketflow.order.dto.OrderCancelDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.observability.Metrics;
import com.ticketflow.order.service.order.OrderService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 延迟订单取消消费者测试。
 * 覆盖：正常取消、终态幂等 noop、非终态失败抛异常保留重试，以及对应指标计数。
 */
class DelayOrderCancelConsumerTest {

    private DelayOrderCancelConsumer delayOrderCancelConsumer;

    private OrderService orderService;

    private SimpleMeterRegistry meterRegistry;

    @BeforeAll
    static void initSpringUtil() {
        ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
        when(context.getEnvironment()).thenReturn(mock(ConfigurableEnvironment.class));
        new SpringUtil().initialize(context);
    }

    @AfterAll
    static void clearSpringUtil() {
        new SpringUtil().initialize(null);
    }

    @BeforeEach
    void setUp() {
        orderService = mock(OrderService.class);
        meterRegistry = new SimpleMeterRegistry();
        delayOrderCancelConsumer = new DelayOrderCancelConsumer(orderService, meterRegistry);
    }

    private String buildContent() {
        DelayOrderCancelMessageDto module = new DelayOrderCancelMessageDto();
        module.setMessageTraceId(1L);
        module.setMessageId(2L);
        module.setProgramId(3L);
        module.setOrderNumber(4L);
        return JSON.toJSONString(module);
    }

    private double metricCount(String result) {
        Counter counter = meterRegistry.find(Metrics.DELAY_ORDER_CANCEL_CONSUME_TOTAL)
                .tag(Metrics.RESULT, result).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void 正常流程取消成功并记录cancelled指标() {
        when(orderService.cancel(any(OrderCancelDto.class))).thenReturn(true);

        delayOrderCancelConsumer.execute(buildContent());

        verify(orderService).cancel(any(OrderCancelDto.class));
        assertEquals(1.0, metricCount(Metrics.RESULT_CANCELLED));
        assertEquals(0.0, metricCount(Metrics.RESULT_NOOP));
        assertEquals(0.0, metricCount(Metrics.RESULT_ERROR));
    }

    @Test
    void 取消抛订单已支付终态_视为消费成功记noop() {
        when(orderService.cancel(any(OrderCancelDto.class)))
                .thenThrow(new TicketFlowFrameException(BaseCode.ORDER_PAY));

        delayOrderCancelConsumer.execute(buildContent());

        assertEquals(1.0, metricCount(Metrics.RESULT_NOOP));
        assertEquals(0.0, metricCount(Metrics.RESULT_ERROR));
    }

    @Test
    void 取消抛订单不存在_视为消费成功不重试() {
        when(orderService.cancel(any(OrderCancelDto.class)))
                .thenThrow(new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST));

        delayOrderCancelConsumer.execute(buildContent());

        assertEquals(1.0, metricCount(Metrics.RESULT_NOOP));
        assertEquals(0.0, metricCount(Metrics.RESULT_ERROR));
    }

    @Test
    void 取消抛非终态业务失败_标记失败并抛出交给框架重试() {
        when(orderService.cancel(any(OrderCancelDto.class)))
                .thenThrow(new TicketFlowFrameException(BaseCode.TICKET_USER_ORDER_NOT_EXIST));

        TicketFlowFrameException thrown = assertThrows(TicketFlowFrameException.class,
                () -> delayOrderCancelConsumer.execute(buildContent()));
        assertNotNull(thrown.getMessage());
        assertEquals(1.0, metricCount(Metrics.RESULT_ERROR));
        assertEquals(0.0, metricCount(Metrics.RESULT_CANCELLED));
    }

    @Test
    void 取消系统异常_标记失败并抛出交给框架重试() {
        when(orderService.cancel(any(OrderCancelDto.class))).thenThrow(new RuntimeException("db异常"));

        TicketFlowFrameException thrown = assertThrows(TicketFlowFrameException.class,
                () -> delayOrderCancelConsumer.execute(buildContent()));
        assertNotNull(thrown.getMessage());
        assertEquals(1.0, metricCount(Metrics.RESULT_ERROR));
    }

    @Test
    void 取消失败返回false_标记失败并抛出() {
        when(orderService.cancel(any(OrderCancelDto.class))).thenReturn(false);

        assertThrows(TicketFlowFrameException.class, () -> delayOrderCancelConsumer.execute(buildContent()));
        assertEquals(1.0, metricCount(Metrics.RESULT_ERROR));
    }

    @Test
    void 消息内容为空时抛异常交给框架重试() {
        assertThrows(TicketFlowFrameException.class, () -> delayOrderCancelConsumer.execute(""));

        verify(orderService, never()).cancel(any(OrderCancelDto.class));
    }
}
