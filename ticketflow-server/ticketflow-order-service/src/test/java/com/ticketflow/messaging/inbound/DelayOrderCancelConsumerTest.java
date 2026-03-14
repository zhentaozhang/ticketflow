package com.ticketflow.messaging.inbound;

import com.alibaba.fastjson.JSON;
import com.ticketflow.client.MessageRecordClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.dto.InsertMessageConsumerRecordDto;
import com.ticketflow.dto.MessageIdDto;
import com.ticketflow.dto.OrderCancelDto;
import com.ticketflow.dto.UpdateMessageConsumerRecordDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.MessageConsumerStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.dto.DelayOrderCancelMessageDto;
import com.ticketflow.service.OrderService;
import com.ticketflow.vo.MessageConsumerRecordVo;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 延迟订单取消消费者测试。
 * 覆盖：api-data 查询/插入消费记录失败或异常时不阻断取消（方案A）、
 * 正常流程、已消费成功跳过
 */
class DelayOrderCancelConsumerTest {

    private DelayOrderCancelConsumer delayOrderCancelConsumer;

    private OrderService orderService;

    private MessageRecordClient messageRecordClient;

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
        messageRecordClient = mock(MessageRecordClient.class);
        delayOrderCancelConsumer = new DelayOrderCancelConsumer(orderService, messageRecordClient);
    }

    private String buildContent() {
        DelayOrderCancelMessageDto module = new DelayOrderCancelMessageDto();
        module.setMessageTraceId(1L);
        module.setMessageId(2L);
        module.setProgramId(3L);
        module.setOrderNumber(4L);
        return JSON.toJSONString(module);
    }

    @Test
    void 正常流程消费成功并更新记录() {
        when(messageRecordClient.getMessageConsumerByMessageId(any(MessageIdDto.class))).thenReturn(ApiResponse.ok(null));
        MessageConsumerRecordVo recordVo = new MessageConsumerRecordVo();
        recordVo.setId(9L);
        recordVo.setMessageConsumerCount(1);
        when(messageRecordClient.insertMessageConsumerRecord(any(InsertMessageConsumerRecordDto.class)))
                .thenReturn(ApiResponse.ok(recordVo));
        when(orderService.cancel(any(OrderCancelDto.class))).thenReturn(true);

        delayOrderCancelConsumer.execute(buildContent());

        ArgumentCaptor<UpdateMessageConsumerRecordDto> captor = ArgumentCaptor.forClass(UpdateMessageConsumerRecordDto.class);
        verify(messageRecordClient).updateMessageConsumerRecord(captor.capture());
        assertEquals(9L, captor.getValue().getId());
        assertEquals(MessageConsumerStatus.CONSUMER_SUCCESS.getCode(), captor.getValue().getMessageConsumerStatus());
    }

    @Test
    void 取消抛订单已支付终态_视为消费成功() {
        when(messageRecordClient.getMessageConsumerByMessageId(any(MessageIdDto.class))).thenReturn(ApiResponse.ok(null));
        MessageConsumerRecordVo recordVo = new MessageConsumerRecordVo();
        recordVo.setId(9L);
        recordVo.setMessageConsumerCount(1);
        when(messageRecordClient.insertMessageConsumerRecord(any(InsertMessageConsumerRecordDto.class)))
                .thenReturn(ApiResponse.ok(recordVo));
        when(orderService.cancel(any(OrderCancelDto.class)))
                .thenThrow(new TicketFlowFrameException(BaseCode.ORDER_PAY));

        delayOrderCancelConsumer.execute(buildContent());

        ArgumentCaptor<UpdateMessageConsumerRecordDto> captor = ArgumentCaptor.forClass(UpdateMessageConsumerRecordDto.class);
        verify(messageRecordClient).updateMessageConsumerRecord(captor.capture());
        assertEquals(MessageConsumerStatus.CONSUMER_SUCCESS.getCode(), captor.getValue().getMessageConsumerStatus());
    }

    @Test
    void 取消抛订单不存在_视为消费成功不重试() {
        when(messageRecordClient.getMessageConsumerByMessageId(any(MessageIdDto.class))).thenReturn(ApiResponse.ok(null));
        MessageConsumerRecordVo recordVo = new MessageConsumerRecordVo();
        recordVo.setId(9L);
        recordVo.setMessageConsumerCount(1);
        when(messageRecordClient.insertMessageConsumerRecord(any(InsertMessageConsumerRecordDto.class)))
                .thenReturn(ApiResponse.ok(recordVo));
        when(orderService.cancel(any(OrderCancelDto.class)))
                .thenThrow(new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST));

        // 订单不存在意味着这条延迟消息对应的订单压根没落库（被 60s 丢弃闸挡掉，或建单最终失败已回滚座位），
        // 重投多少次都查不到。当成可重试失败时三次退避会全撞在连接池排队上 → 转死信，
        // 压测里放大出 644 次 40015 与 3846 条死信。所以按终态处理：不抛出、标成功。
        // 「订单只是还没落库」由 UnpaidOrderCancelTask 每 5 分钟兜底扫描覆盖，不会漏关单。
        delayOrderCancelConsumer.execute(buildContent());

        ArgumentCaptor<UpdateMessageConsumerRecordDto> captor = ArgumentCaptor.forClass(UpdateMessageConsumerRecordDto.class);
        verify(messageRecordClient).updateMessageConsumerRecord(captor.capture());
        assertEquals(MessageConsumerStatus.CONSUMER_SUCCESS.getCode(), captor.getValue().getMessageConsumerStatus());
    }

    @Test
    void 取消抛非终态业务失败_标记失败并抛出交给框架重试() {
        when(messageRecordClient.getMessageConsumerByMessageId(any(MessageIdDto.class))).thenReturn(ApiResponse.ok(null));
        MessageConsumerRecordVo recordVo = new MessageConsumerRecordVo();
        recordVo.setId(9L);
        recordVo.setMessageConsumerCount(1);
        when(messageRecordClient.insertMessageConsumerRecord(any(InsertMessageConsumerRecordDto.class)))
                .thenReturn(ApiResponse.ok(recordVo));
        when(orderService.cancel(any(OrderCancelDto.class)))
                .thenThrow(new TicketFlowFrameException(BaseCode.TICKET_USER_ORDER_NOT_EXIST));

        // 关键行为：非终态失败不能吞掉。必须抛出去，框架才会按退避重投，超过 maxRetry 才进死信。
        // 异常若吞在消费者里，框架永远认为消费成功 → maxRetry 与死信形同虚设。
        TicketFlowFrameException thrown = assertThrows(TicketFlowFrameException.class,
                () -> delayOrderCancelConsumer.execute(buildContent()));
        // 回归：TicketFlowFrameException 的 @Data message 字段曾覆盖 Throwable.getMessage()，
        // 且该构造器未赋值 → 抛出的是 null 消息，前端/日志都看不到原因。
        assertNotNull(thrown.getMessage());

        ArgumentCaptor<UpdateMessageConsumerRecordDto> captor = ArgumentCaptor.forClass(UpdateMessageConsumerRecordDto.class);
        verify(messageRecordClient).updateMessageConsumerRecord(captor.capture());
        assertEquals(MessageConsumerStatus.CONSUMER_FAIL.getCode(), captor.getValue().getMessageConsumerStatus());
    }

    @Test
    void 消息内容为空时抛异常交给框架重试() {
        // 不能直接 return：框架按「消费成功」处理，这条消息彻底消失，连死信里都没有。
        assertThrows(TicketFlowFrameException.class, () -> delayOrderCancelConsumer.execute(""));

        verify(orderService, never()).cancel(any(OrderCancelDto.class));
    }

    @Test
    void 查询消费记录业务码失败时仍执行取消() {
        when(messageRecordClient.getMessageConsumerByMessageId(any(MessageIdDto.class))).thenReturn(ApiResponse.error("查询失败"));
        when(orderService.cancel(any(OrderCancelDto.class))).thenReturn(true);

        delayOrderCancelConsumer.execute(buildContent());

        verify(orderService).cancel(any(OrderCancelDto.class));
    }

    @Test
    void 查询消费记录异常时仍执行取消() {
        doThrow(new RuntimeException("rpc异常")).when(messageRecordClient).getMessageConsumerByMessageId(any(MessageIdDto.class));
        when(orderService.cancel(any(OrderCancelDto.class))).thenReturn(true);

        delayOrderCancelConsumer.execute(buildContent());

        verify(orderService).cancel(any(OrderCancelDto.class));
    }

    @Test
    void 插入消费记录业务码失败时仍执行取消() {
        when(messageRecordClient.getMessageConsumerByMessageId(any(MessageIdDto.class))).thenReturn(ApiResponse.ok(null));
        when(messageRecordClient.insertMessageConsumerRecord(any(InsertMessageConsumerRecordDto.class)))
                .thenReturn(ApiResponse.error("插入失败"));
        when(orderService.cancel(any(OrderCancelDto.class))).thenReturn(true);

        delayOrderCancelConsumer.execute(buildContent());

        verify(orderService).cancel(any(OrderCancelDto.class));
    }

    @Test
    void 插入消费记录异常时仍执行取消() {
        when(messageRecordClient.getMessageConsumerByMessageId(any(MessageIdDto.class))).thenReturn(ApiResponse.ok(null));
        doThrow(new RuntimeException("rpc异常")).when(messageRecordClient).insertMessageConsumerRecord(any(InsertMessageConsumerRecordDto.class));
        when(orderService.cancel(any(OrderCancelDto.class))).thenReturn(true);

        delayOrderCancelConsumer.execute(buildContent());

        verify(orderService).cancel(any(OrderCancelDto.class));
    }

    @Test
    void 已消费成功时不重复取消() {
        MessageConsumerRecordVo existRecordVo = new MessageConsumerRecordVo();
        existRecordVo.setMessageConsumerStatus(MessageConsumerStatus.CONSUMER_SUCCESS.getCode());
        when(messageRecordClient.getMessageConsumerByMessageId(any(MessageIdDto.class))).thenReturn(ApiResponse.ok(existRecordVo));

        delayOrderCancelConsumer.execute(buildContent());

        verify(orderService, never()).cancel(any(OrderCancelDto.class));
    }
}