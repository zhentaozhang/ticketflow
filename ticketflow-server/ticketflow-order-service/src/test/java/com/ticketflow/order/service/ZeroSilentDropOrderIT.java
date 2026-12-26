package com.ticketflow.order.service;

import com.ticketflow.order.service.order.BatchCreateService;

import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.contract.dto.OrderTicketUserCreateDto;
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
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 零静默丢单契约测试：延迟超过支付窗口的已受理消息不以 404 消失，而是 CANCEL 终态落库并投递 RELEASED 投影。
 */
class ZeroSilentDropOrderIT {

    @Test
    @SuppressWarnings("unchecked")
    void expiredAcceptedOrderShouldPersistAsCancelAndEmitReleaseEvent() {
        OrderMapper orderMapper = mock(OrderMapper.class);
        OrderTicketUserMapper ticketUserMapper = mock(OrderTicketUserMapper.class);
        OrderTicketUserRecordMapper recordMapper = mock(OrderTicketUserRecordMapper.class);
        OrderProgramMapper programMapper = mock(OrderProgramMapper.class);
        ProgramSyncMapper syncMapper = mock(ProgramSyncMapper.class);
        RedisCache redisCache = mock(RedisCache.class);
        KafkaTemplate<String, String> kafkaTemplate = mock(KafkaTemplate.class);
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(orderMapper.selectExistingOrderNumbers(any())).thenReturn(List.of());
        SqlSessionFactory factory = mock(SqlSessionFactory.class);
        SqlSession session = mock(SqlSession.class);
        when(factory.openSession(org.apache.ibatis.session.ExecutorType.BATCH)).thenReturn(session);
        when(session.getMapper(OrderMapper.class)).thenReturn(orderMapper);
        when(session.getMapper(OrderTicketUserMapper.class)).thenReturn(ticketUserMapper);
        when(session.getMapper(OrderTicketUserRecordMapper.class)).thenReturn(recordMapper);
        when(session.getMapper(OrderProgramMapper.class)).thenReturn(programMapper);
        when(session.getMapper(ProgramSyncMapper.class)).thenReturn(syncMapper);
        UidGenerator uid = mock(UidGenerator.class);
        when(uid.getUid()).thenReturn(1L, 2L, 3L, 4L, 5L);
        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        when(tx.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        BatchCreateService service = new BatchCreateService(uid, orderMapper, ticketUserMapper,
                recordMapper, programMapper, syncMapper, redisCache,
                new TransactionTemplate(tx), factory, kafkaTemplate,
                mock(com.ticketflow.order.service.order.ProgramCacheReverseService.class));

        OrderCreateMq mq = new OrderCreateMq();
        mq.setIdentifierId(9L);
        mq.setOrderNumber(9001L);
        mq.setProgramId(10L);
        mq.setUserId(100L);
        mq.setOrderPrice(new BigDecimal("100.00"));
        mq.setCreateOrderTime(new Date(System.currentTimeMillis() - 180_000L));
        mq.setOrderVersion(2);
        OrderTicketUserCreateDto dto = new OrderTicketUserCreateDto();
        dto.setOrderNumber(9001L);
        dto.setProgramId(10L);
        dto.setUserId(100L);
        dto.setTicketUserId(200L);
        dto.setSeatId(300L);
        dto.setSeatInfo("A-1");
        dto.setTicketCategoryId(60L);
        dto.setOrderPrice(new BigDecimal("100.00"));
        dto.setCreateOrderTime(mq.getCreateOrderTime());
        mq.setOrderTicketUserCreateDtoList(List.of(dto));

        BatchCreateResult result = service.createBatch(List.of(mq));
        assertEquals(1, result.createdCount());
        ArgumentCaptor<com.ticketflow.order.entity.Order> orderCaptor =
                ArgumentCaptor.forClass(com.ticketflow.order.entity.Order.class);
        verify(orderMapper).insert(orderCaptor.capture());
        assertEquals(2, orderCaptor.getValue().getOrderStatus());

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(anyString(), anyString(), payloadCaptor.capture());
        assertTrue(payloadCaptor.getValue().contains("\"targetLockStatus\":12"));
        assertTrue(payloadCaptor.getValue().contains("\"operateOrderStatus\":2"));
    }
}
