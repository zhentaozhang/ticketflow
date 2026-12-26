package com.ticketflow.order.messaging.inbound.kafka;

import com.alibaba.fastjson.JSON;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.contract.domain.DiscardOrder;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.contract.dto.OrderTicketUserCreateDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.DiscardOrderReason;
import com.ticketflow.enums.OrderVersion;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.order.service.order.BatchCreateService;
import com.ticketflow.order.service.order.OrderService;
import com.ticketflow.order.domain.BatchCreateResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * CreateOrderConsumer 消费测试：
 * 1. 延迟超过 MESSAGE_DELAY_TIME 的消息：丢弃前回滚 Redis 座位（rollbackProgramSeatByDiscard）
 *    并写入 DISCARD_ORDER + Prometheus 计数
 * 2. 延迟未超时的消息：走正常建单（createMq），不回滚
 * 3. 回滚失败不阻断丢弃记录写入
 * 4. 建单失败不再被吞掉，异常上抛给容器的错误处理器（重试/留痕由它决定）
 * 5. 重试穷尽的恢复回调（DiscardRecorder）：留痕 + 指标，且自身不抛异常
 *
 * 说明：SpringUtil 静态容器需 @BeforeAll 初始化（createRedisKey 依赖前缀）。
 */
class CreateOrderConsumerTest {

    private OrderService orderService;
    private BatchCreateService orderBatchCreateService;
    private RedisCache redisCache;
    private MeterRegistry meterRegistry;
    private KafkaTemplate<String, String> kafkaTemplate;
    private DiscardRecorder discardRecorder;
    private CreateOrderConsumer createOrderConsumer;

    private static final String TOPIC = "create_order";
    private static final Long ORDER_NUMBER = 1001L;
    private static final Long USER_ID = 1L;
    private static final Long PROGRAM_ID = 10L;
    private static final Long IDENTIFIER_ID = 99L;
    private static final Long TICKET_CATEGORY_ID = 200L;
    private static final Long SEAT_ID = 3000L;
    private static final Long TICKET_USER_ID = 4000L;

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
        orderBatchCreateService = mock(BatchCreateService.class);
        BatchCreateResult batchResult = new BatchCreateResult();
        batchResult.addCreated(ORDER_NUMBER);
        lenient().when(orderBatchCreateService.createBatch(anyList())).thenReturn(batchResult);
        redisCache = mock(RedisCache.class);
        meterRegistry = mock(MeterRegistry.class);
        kafkaTemplate = mock(KafkaTemplate.class);
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
        when(meterRegistry.counter(anyString(), any(String[].class))).thenReturn(mock(Counter.class));
        when(meterRegistry.timer(anyString(), any(String[].class))).thenReturn(mock(Timer.class));
        discardRecorder = new DiscardRecorder(redisCache, meterRegistry, kafkaTemplate);
        createOrderConsumer = new CreateOrderConsumer(orderService, orderBatchCreateService, discardRecorder, meterRegistry);
    }

    @Test
    void 单条非法JSON应跳过不拖垮整批() {
        ConsumerRecord<String, String> bad = new ConsumerRecord<>(TOPIC, 0, 0, "1", "not-a-json");
        ConsumerRecord<String, String> good = new ConsumerRecord<>(TOPIC, 0, 1, "1",
                JSON.toJSONString(buildOrderCreateMq(new Date())));

        createOrderConsumer.consumerOrderMessages(List.of(bad, good));

        ArgumentCaptor<List<OrderCreateMq>> captor = ArgumentCaptor.forClass(List.class);
        verify(orderBatchCreateService).createBatch(captor.capture());
        assertEquals(1, captor.getValue().size());
        assertEquals(ORDER_NUMBER, captor.getValue().get(0).getOrderNumber());
    }

    private OrderCreateMq buildOrderCreateMq(Date createOrderTime) {
        OrderCreateMq orderCreateMq = new OrderCreateMq();
        orderCreateMq.setIdentifierId(IDENTIFIER_ID);
        orderCreateMq.setOrderNumber(ORDER_NUMBER);
        orderCreateMq.setProgramId(PROGRAM_ID);
        orderCreateMq.setUserId(USER_ID);
        orderCreateMq.setCreateOrderTime(createOrderTime);
        orderCreateMq.setOrderVersion(OrderVersion.V2_VERSION.getValue());
        OrderTicketUserCreateDto dto = new OrderTicketUserCreateDto();
        dto.setOrderNumber(ORDER_NUMBER);
        dto.setProgramId(PROGRAM_ID);
        dto.setUserId(USER_ID);
        dto.setTicketUserId(TICKET_USER_ID);
        dto.setSeatId(SEAT_ID);
        dto.setSeatInfo("A-1-1");
        dto.setTicketCategoryId(TICKET_CATEGORY_ID);
        dto.setOrderPrice(new BigDecimal("100.00"));
        dto.setCreateOrderTime(createOrderTime);
        orderCreateMq.setOrderTicketUserCreateDtoList(List.of(dto));
        return orderCreateMq;
    }

    private ConsumerRecord<String, String> buildConsumerRecord(OrderCreateMq orderCreateMq) {
        long timestamp = (orderCreateMq != null && orderCreateMq.getCreateOrderTime() != null)
                ? orderCreateMq.getCreateOrderTime().getTime()
                : System.currentTimeMillis();
        return new ConsumerRecord<>(TOPIC, 0, 0L, timestamp,
                org.apache.kafka.common.record.TimestampType.CREATE_TIME, 0L, 0, 0,
                String.valueOf(ORDER_NUMBER), JSON.toJSONString(orderCreateMq));
    }

    @Test
    void 重试穷尽后写丢弃记录并上报指标() {
        OrderCreateMq orderCreateMq = buildOrderCreateMq(new Date(System.currentTimeMillis() - 1000L));

        discardRecorder.accept(buildConsumerRecord(orderCreateMq), new RuntimeException("Feign 超时"));

        ArgumentCaptor<DiscardOrder> discardCaptor = ArgumentCaptor.forClass(DiscardOrder.class);
        verify(redisCache).rightPushForList(eq(RedisKeyBuild.createRedisKey(RedisKeyManage.DISCARD_ORDER, PROGRAM_ID)),
                discardCaptor.capture());
        assertEquals(ORDER_NUMBER, discardCaptor.getValue().getOrderCreateMq().getOrderNumber());
        assertEquals(DiscardOrderReason.CREATE_ORDER_FAIL.getCode(), discardCaptor.getValue().getDiscardOrderReason());
        verify(meterRegistry).counter(eq(Metrics.ORDER_CREATE_FAIL_TOTAL),
                eq(Metrics.REASON), eq(Metrics.REASON_CREATE_ORDER_FAIL));
    }

    @Test
    void 重试穷尽后消息体无法解析时只记日志不抛异常() {
        ConsumerRecord<String, String> brokenRecord =
                new ConsumerRecord<>(TOPIC, 0, 0L, String.valueOf(ORDER_NUMBER), "not-a-json");

        assertDoesNotThrow(() -> discardRecorder.accept(brokenRecord, new RuntimeException("处理失败")));
        verify(redisCache, never()).rightPushForList(any(), any());
    }

    @Test
    void 重试穷尽后留痕失败不抛异常避免分区卡死() {
        OrderCreateMq orderCreateMq = buildOrderCreateMq(new Date(System.currentTimeMillis() - 1000L));
        doThrow(new RuntimeException("redis 不可用")).when(redisCache).rightPushForList(any(), any());

        assertDoesNotThrow(() -> discardRecorder.accept(buildConsumerRecord(orderCreateMq),
                new RuntimeException("处理失败")));
    }

    @Test
    void 重试穷尽且Redis与Kafka都失败时拒绝提交offset() {
        OrderCreateMq orderCreateMq = buildOrderCreateMq(new Date(System.currentTimeMillis() - 1000L));
        doThrow(new RuntimeException("redis 不可用")).when(redisCache).rightPushForList(any(), any());
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("kafka 不可用"));

        assertThrows(RuntimeException.class, () -> discardRecorder.accept(buildConsumerRecord(orderCreateMq),
                new RuntimeException("处理失败")));
    }
    @Test
    void 超时消息不再静默丢弃而是正常落库() {
        OrderCreateMq orderCreateMq = buildOrderCreateMq(new Date(System.currentTimeMillis() - 61000L));
        createOrderConsumer.consumerOrderMessages(List.of(buildConsumerRecord(orderCreateMq)));

        verify(orderBatchCreateService).createBatch(List.of(orderCreateMq));
        verify(orderService, never()).rollbackProgramSeatByDiscard(any());
        verify(redisCache, never()).rightPushForList(any(), any());
    }

    @Test
    void 消费延迟会记成指标() {
        OrderCreateMq orderCreateMq = buildOrderCreateMq(new Date(System.currentTimeMillis() - 1000L));
        createOrderConsumer.consumerOrderMessages(List.of(buildConsumerRecord(orderCreateMq)));

        verify(meterRegistry).timer(eq(Metrics.ORDER_CREATE_DELAY_SECONDS), eq(Metrics.VERSION), anyString());
    }

    @Test
    void 建单失败时异常上抛给错误处理器() {
        OrderCreateMq orderCreateMq = buildOrderCreateMq(new Date(System.currentTimeMillis() - 1000L));
        TicketFlowFrameException businessException = new TicketFlowFrameException(BaseCode.SEAT_IS_NOT_NOT_SOLD);
        when(orderBatchCreateService.createBatch(anyList())).thenThrow(businessException);

        TicketFlowFrameException thrown = assertThrows(TicketFlowFrameException.class,
                () -> createOrderConsumer.consumerOrderMessages(List.of(buildConsumerRecord(orderCreateMq))));

        assertSame(businessException, thrown);
        verify(redisCache, never()).rightPushForList(any(), any());
    }

}
