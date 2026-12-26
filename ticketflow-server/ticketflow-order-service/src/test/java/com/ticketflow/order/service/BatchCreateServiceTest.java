package com.ticketflow.order.service;

import com.ticketflow.order.service.order.BatchCreateService;

import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.contract.dto.OrderTicketUserCreateDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderProgramMapper;
import com.ticketflow.order.mapper.ProgramSyncMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import com.ticketflow.order.mapper.OrderTicketUserRecordMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.order.domain.BatchCreateResult;
import com.ticketflow.idgenerator.UidGenerator;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 微批建单单测：跨分片批量落库、重复订单幂等过滤、同事务 LOCK outbox 与投影事件批量发送。
 */
class BatchCreateServiceTest {

    private OrderMapper orderMapper;
    private OrderTicketUserMapper ticketUserMapper;
    private OrderTicketUserRecordMapper ticketUserRecordMapper;
    private OrderProgramMapper orderProgramMapper;
    private ProgramSyncMapper syncMapper;
    private RedisCache redisCache;
    private KafkaTemplate<String, String> kafkaTemplate;
    private com.ticketflow.order.service.order.ProgramCacheReverseService programCacheReverseService;
    private BatchCreateService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        orderMapper = mock(OrderMapper.class);
        ticketUserMapper = mock(OrderTicketUserMapper.class);
        ticketUserRecordMapper = mock(OrderTicketUserRecordMapper.class);
        orderProgramMapper = mock(OrderProgramMapper.class);
        syncMapper = mock(ProgramSyncMapper.class);
        redisCache = mock(RedisCache.class);
        kafkaTemplate = mock(KafkaTemplate.class);
        programCacheReverseService = mock(com.ticketflow.order.service.order.ProgramCacheReverseService.class);
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(syncMapper.markDoneBatch(any())).thenReturn(0);

        SqlSessionFactory sqlSessionFactory = mock(SqlSessionFactory.class);
        SqlSession sqlSession = mock(SqlSession.class);
        when(sqlSessionFactory.openSession(org.apache.ibatis.session.ExecutorType.BATCH)).thenReturn(sqlSession);
        when(sqlSession.getMapper(OrderMapper.class)).thenReturn(orderMapper);
        when(sqlSession.getMapper(OrderTicketUserMapper.class)).thenReturn(ticketUserMapper);
        when(sqlSession.getMapper(OrderTicketUserRecordMapper.class)).thenReturn(ticketUserRecordMapper);
        when(sqlSession.getMapper(OrderProgramMapper.class)).thenReturn(orderProgramMapper);
        when(sqlSession.getMapper(ProgramSyncMapper.class)).thenReturn(syncMapper);

        UidGenerator uidGenerator = mock(UidGenerator.class);
        AtomicLong uid = new AtomicLong(1L);
        when(uidGenerator.getUid()).thenAnswer(invocation -> uid.getAndIncrement());

        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        TransactionTemplate transactionTemplate = new TransactionTemplate(txManager);

        service = new BatchCreateService(uidGenerator, orderMapper, ticketUserMapper,
                ticketUserRecordMapper, orderProgramMapper, syncMapper, redisCache,
                transactionTemplate, sqlSessionFactory, kafkaTemplate, programCacheReverseService);
    }

    private OrderCreateMq buildMessage(long orderNumber) {
        OrderCreateMq mq = new OrderCreateMq();
        mq.setOrderNumber(orderNumber);
        mq.setProgramId(10L);
        mq.setUserId(20L);
        mq.setIdentifierId(30L);
        mq.setOrderPrice(new BigDecimal("100.00"));
        mq.setCreateOrderTime(new Date());
        mq.setOrderVersion(2);
        OrderTicketUserCreateDto dto = new OrderTicketUserCreateDto();
        dto.setOrderNumber(orderNumber);
        dto.setProgramId(10L);
        dto.setUserId(20L);
        dto.setTicketUserId(40L);
        dto.setSeatId(orderNumber % 1000 + 5000);
        dto.setSeatInfo("A-1");
        dto.setTicketCategoryId(60L);
        dto.setOrderPrice(new BigDecimal("100.00"));
        dto.setCreateOrderTime(new Date());
        mq.setOrderTicketUserCreateDtoList(List.of(dto));
        return mq;
    }

    @Test
    void 过期落库订单应回补Redis座位与限购计数() {
        OrderCreateMq mq = buildMessage(1001);
        mq.setCreateOrderTime(new Date(System.currentTimeMillis() - 10 * 60_000L));
        when(orderMapper.selectExistingOrderNumbers(any())).thenReturn(List.of());

        service.createBatch(List.of(mq));

        verify(programCacheReverseService).convergeProgramCache(eq(10L), eq(1001L),
                anyMap(), eq(com.ticketflow.enums.OrderStatus.CANCEL), eq(30L), eq(20L), anyList());
        verify(programCacheReverseService).safeRollbackAccountOrderCount(20L, 10L, 1);
    }

    @Test
    void 跨分片200条批量落库并生成LOCK_outbox且零Feign() {
        List<OrderCreateMq> messages = new ArrayList<>();
        for (long i = 1; i <= 200; i++) {
            messages.add(buildMessage(i));
        }
        when(orderMapper.selectExistingOrderNumbers(any())).thenReturn(List.of());

        BatchCreateResult result = service.createBatch(messages);

        assertEquals(200, result.createdCount());
        verify(orderMapper, times(200)).insert(any(Order.class));
        verify(syncMapper, times(200)).enqueue(anyLong(), any(), anyString());
        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(syncMapper, times(200)).enqueue(anyLong(), any(), payloadCaptor.capture());
        assertTrue(payloadCaptor.getAllValues().stream()
                .allMatch(payload -> payload.contains("\"targetLockStatus\":11")));
        verify(kafkaTemplate, times(200)).send(anyString(), anyString(), anyString());
        ArgumentCaptor<List<Long>> doneCaptor = ArgumentCaptor.forClass(List.class);
        verify(syncMapper, times(1)).markDoneBatch(doneCaptor.capture());
        assertEquals(200, doneCaptor.getValue().size());
        ArgumentCaptor<java.util.Map> batchCaptor = ArgumentCaptor.forClass(java.util.Map.class);
        verify(redisCache, times(1)).setBatch(batchCaptor.capture(), eq(10L),
                any(java.util.concurrent.TimeUnit.class));
        assertEquals(200, batchCaptor.getValue().size());
    }

    @Test
    void 批内夹杂5条已存在订单时过滤后其余195条正常落库() {
        List<OrderCreateMq> messages = new ArrayList<>();
        List<Long> existing = new ArrayList<>();
        for (long i = 1; i <= 200; i++) {
            messages.add(buildMessage(i));
            if (i <= 5) {
                existing.add(i);
            }
        }
        when(orderMapper.selectExistingOrderNumbers(any())).thenReturn(existing);

        BatchCreateResult result = service.createBatch(messages);

        assertEquals(195, result.createdCount());
        assertEquals(5, result.getDuplicateOrderNumbers().size());
        verify(orderMapper, times(195)).insert(any(Order.class));
        verify(syncMapper, times(195)).enqueue(anyLong(), any(), anyString());
    }
}
