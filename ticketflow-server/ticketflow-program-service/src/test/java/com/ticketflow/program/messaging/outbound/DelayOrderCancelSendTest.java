package com.ticketflow.program.messaging.outbound;

import com.ticketflow.core.SpringUtil;
import com.ticketflow.program.dto.DelayOrderCancelDto;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redisson.delayqueue.DelayQueueContext;
import com.ticketflow.idgenerator.UidGenerator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 延迟订单取消消息发送测试。
 * 覆盖：正常投递成功指标、投递失败不阻塞主流程并记失败指标、开关关闭不发送。
 */
class DelayOrderCancelSendTest {

    private DelayOrderCancelSend delayOrderCancelSend;

    private DelayQueueContext delayQueueContext;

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
        UidGenerator uidGenerator = mock(UidGenerator.class);
        when(uidGenerator.getUid()).thenReturn(1000L);
        delayQueueContext = mock(DelayQueueContext.class);
        meterRegistry = new SimpleMeterRegistry();
        delayOrderCancelSend = new DelayOrderCancelSend(uidGenerator, delayQueueContext, meterRegistry);
        ReflectionTestUtils.setField(delayOrderCancelSend, "delayOrderCancel", true);
    }

    private DelayOrderCancelDto buildDto() {
        DelayOrderCancelDto dto = new DelayOrderCancelDto();
        dto.setProgramId(1L);
        dto.setOrderNumber(100L);
        return dto;
    }

    private double metricCount(String result) {
        Counter counter = meterRegistry.find(Metrics.DELAY_ORDER_CANCEL_SEND_TOTAL)
                .tag(Metrics.RESULT, result).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void 正常投递成功并记录成功指标() {
        delayOrderCancelSend.sendMessage(buildDto());

        verify(delayQueueContext).sendMessage(anyString(), anyString(), anyLong(), any(TimeUnit.class));
        assertEquals(1.0, metricCount(Metrics.RESULT_SUCCESS));
        assertEquals(0.0, metricCount(Metrics.RESULT_FAIL));
    }

    @Test
    void 投递失败不抛异常并记录失败指标() {
        doThrow(new RuntimeException("redis异常")).when(delayQueueContext)
                .sendMessage(anyString(), anyString(), anyLong(), any(TimeUnit.class));

        delayOrderCancelSend.sendMessage(buildDto());

        assertEquals(0.0, metricCount(Metrics.RESULT_SUCCESS));
        assertEquals(1.0, metricCount(Metrics.RESULT_FAIL));
    }

    @Test
    void 开关关闭时不发送延迟消息也不记指标() {
        ReflectionTestUtils.setField(delayOrderCancelSend, "delayOrderCancel", false);

        delayOrderCancelSend.sendMessage(buildDto());

        verify(delayQueueContext, never()).sendMessage(anyString(), anyString(), anyLong(), any(TimeUnit.class));
        assertEquals(0, meterRegistry.find(Metrics.DELAY_ORDER_CANCEL_SEND_TOTAL).counters().size());
    }
}
