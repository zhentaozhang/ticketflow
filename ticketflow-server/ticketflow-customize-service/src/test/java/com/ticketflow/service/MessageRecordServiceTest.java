package com.ticketflow.service;


import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticketflow.dto.BatchExecuteExceptionMessageDto;
import com.ticketflow.dto.MessageRecordDto;
import com.ticketflow.entity.MessageConsumerRecord;
import com.ticketflow.entity.MessageProducerRecord;
import com.ticketflow.enums.MessageConsumerStatus;
import com.ticketflow.enums.MessageSendStatus;
import com.ticketflow.enums.MessageType;
import com.ticketflow.enums.ReconciliationStatus;
import com.ticketflow.mapper.MessageConsumerRecordMapper;
import com.ticketflow.mapper.MessageProducerRecordMapper;
import com.ticketflow.vo.BatchExecuteResultVo;
import com.ticketflow.vo.MessageRecordVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 消息对账的分流：消费成功即算送达，不再要求「发送状态也成功」。
 *
 * 不能只在「发送成功 + 消费成功」时才标对账成功，否则「发送失败 + 消费成功」
 * 这种消息（首次投递超时/异常，消费者其实收到并处理了）既不重投也不标成功，
 * 永远卡在未对账，每分钟被扫一遍。
 */
@ExtendWith(MockitoExtension.class)
class MessageRecordServiceTest {

    @Mock
    private MessageProducerRecordMapper messageProducerRecordMapper;

    @Mock
    private MessageConsumerRecordMapper messageConsumerRecordMapper;

    @Mock
    private MessageProducerRecordService messageProducerRecordService;

    @Mock
    private DelayOrderCancelExceptionMessageHandler exceptionMessageHandler;

    private MessageRecordService messageRecordService;

    @org.junit.jupiter.api.BeforeAll
    static void initTableInfo() {
        com.baomidou.mybatisplus.core.MybatisConfiguration configuration =
                new com.baomidou.mybatisplus.core.MybatisConfiguration();
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, ""),
                MessageProducerRecord.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, ""),
                MessageConsumerRecord.class);
    }

    @BeforeEach
    void setUp() {
        messageRecordService = new MessageRecordService(messageProducerRecordMapper, messageConsumerRecordMapper,
                exceptionMessageHandler, messageProducerRecordService, new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
    }

    private MessageProducerRecord producerRecord() {
        MessageProducerRecord record = new MessageProducerRecord();
        record.setId(1001L);
        record.setMessageId(2001L);
        record.setMessageType(MessageType.DELAY_ORDER_CANCEL.getCode());
        record.setMessageSendStatus(MessageSendStatus.SEND_FAIL.getCode());
        record.setReconciliationStatus(ReconciliationStatus.RECONCILIATION_NO.getCode());
        return record;
    }

    private MessageConsumerRecord consumerRecord(Integer consumerStatus) {
        MessageConsumerRecord record = new MessageConsumerRecord();
        record.setId(3001L);
        record.setMessageId(2001L);
        record.setMessageConsumerStatus(consumerStatus);
        return record;
    }

    @Test
    void 发送失败但消费成功时标记对账成功且不重投() {
        MessageProducerRecord producerRecord = producerRecord();
        MessageConsumerRecord consumerRecord = consumerRecord(MessageConsumerStatus.CONSUMER_SUCCESS.getCode());
        when(exceptionMessageHandler.noReconciliationMessageProducerRecordList())
                .thenReturn(List.of(producerRecord));
        when(messageConsumerRecordMapper.selectList(any())).thenReturn(List.of(consumerRecord));

        assertTrue(messageRecordService.executeReconciliationTask());

        verify(messageProducerRecordService).updateToReconciliationSuccess(producerRecord, consumerRecord);
        verify(exceptionMessageHandler, never()).handle(any());
    }

    @Test
    void 同一消息存在多条消费记录时取消费成功的那条而不是抛重复键异常() {
        MessageProducerRecord producerRecord = producerRecord();
        MessageConsumerRecord failedRecord = consumerRecord(MessageConsumerStatus.CONSUMER_FAIL.getCode());
        failedRecord.setId(3001L);
        MessageConsumerRecord successRecord = consumerRecord(MessageConsumerStatus.CONSUMER_SUCCESS.getCode());
        successRecord.setId(3002L);
        when(exceptionMessageHandler.noReconciliationMessageProducerRecordList())
                .thenReturn(List.of(producerRecord));
        when(messageConsumerRecordMapper.selectList(any()))
                .thenReturn(List.of(failedRecord, successRecord));

        assertTrue(messageRecordService.executeReconciliationTask());

        verify(messageProducerRecordService).updateToReconciliationSuccess(producerRecord, successRecord);
        verify(exceptionMessageHandler, never()).handle(any());
    }

    @Test
    void 消费失败时入重投队列且不写终态() {
        MessageProducerRecord producerRecord = producerRecord();
        MessageConsumerRecord consumerRecord = consumerRecord(MessageConsumerStatus.CONSUMER_FAIL.getCode());
        when(exceptionMessageHandler.noReconciliationMessageProducerRecordList())
                .thenReturn(List.of(producerRecord));
        when(messageConsumerRecordMapper.selectList(any())).thenReturn(List.of(consumerRecord));

        assertTrue(messageRecordService.executeReconciliationTask());

        verify(exceptionMessageHandler).handle(producerRecord);
        verify(messageProducerRecordService, never()).updateToReconciliationSuccess(any(), any());
    }

    @Test
    void 没有消费记录时同样入重投队列() {
        MessageProducerRecord producerRecord = producerRecord();
        when(exceptionMessageHandler.noReconciliationMessageProducerRecordList())
                .thenReturn(List.of(producerRecord));
        when(messageConsumerRecordMapper.selectList(any())).thenReturn(List.of());

        assertTrue(messageRecordService.executeReconciliationTask());

        verify(exceptionMessageHandler).handle(producerRecord);
        verify(messageProducerRecordService, never()).updateToReconciliationSuccess(any(), any());
    }

    @Test
    void 人工重投前把自动重投次数清零() {
        MessageProducerRecord producerRecord = producerRecord();
        producerRecord.setRetryCount(5);
        producerRecord.setReconciliationStatus(ReconciliationStatus.RECONCILIATION_FAIL.getCode());
        when(messageProducerRecordMapper.selectOne(any())).thenReturn(producerRecord);
        // CAS 更新：条件命中才允许清次数（两人同点重投时只有一个赢家）
        when(messageProducerRecordMapper.update(any(), any())).thenReturn(1);
        when(exceptionMessageHandler.handle(any())).thenReturn(true);

        com.ticketflow.dto.ExecuteExceptionMessageDto dto = new com.ticketflow.dto.ExecuteExceptionMessageDto();
        dto.setMessageId(2001L);
        assertTrue(messageRecordService.executeExceptionMessage(dto));

        // 改为 lambdaUpdate + CAS（以读到的 retryCount 为条件），不再用 updateById
        verify(messageProducerRecordMapper).update(any(), any());
        verify(exceptionMessageHandler).handle(producerRecord);
        org.junit.jupiter.api.Assertions.assertEquals(0, producerRecord.getRetryCount());
        org.junit.jupiter.api.Assertions.assertNull(producerRecord.getNextRetryTime());
    }

    @Test
    void page_多维状态筛选检索死信消息() {
        MessageProducerRecord record = producerRecord();
        record.setReconciliationStatus(ReconciliationStatus.RECONCILIATION_FAIL.getCode());

        Page<MessageProducerRecord> pageResult = new Page<>(1, 10);
        pageResult.setRecords(List.of(record));
        pageResult.setTotal(1);

        when(messageProducerRecordMapper.selectPage(any(), any())).thenReturn(pageResult);
        when(messageConsumerRecordMapper.selectList(any())).thenReturn(List.of());

        MessageRecordDto queryDto = new MessageRecordDto();
        queryDto.setPageNumber(1);
        queryDto.setPageSize(10);
        queryDto.setReconciliationStatus(ReconciliationStatus.RECONCILIATION_FAIL.getCode());

        com.ticketflow.page.PageVo<MessageRecordVo> result = messageRecordService.page(queryDto);

        assertEquals(1, result.getList().size());
        assertEquals(ReconciliationStatus.RECONCILIATION_FAIL.getMsg(), result.getList().get(0).getReconciliationStatusName());
        verify(messageProducerRecordMapper).selectPage(any(), any());
    }

    @Test
    void page_同一消息多条消费记录时与对账页显示同一状态() {
        MessageProducerRecord record = producerRecord();
        MessageConsumerRecord failedRecord = consumerRecord(MessageConsumerStatus.CONSUMER_FAIL.getCode());
        failedRecord.setId(3001L);
        MessageConsumerRecord successRecord = consumerRecord(MessageConsumerStatus.CONSUMER_SUCCESS.getCode());
        successRecord.setId(3002L);

        Page<MessageProducerRecord> pageResult = new Page<>(1, 10);
        pageResult.setRecords(List.of(record));
        pageResult.setTotal(1);
        when(messageProducerRecordMapper.selectPage(any(), any())).thenReturn(pageResult);
        when(messageConsumerRecordMapper.selectList(any())).thenReturn(List.of(failedRecord, successRecord));

        MessageRecordDto queryDto = new MessageRecordDto();
        queryDto.setPageNumber(1);
        queryDto.setPageSize(10);

        com.ticketflow.page.PageVo<MessageRecordVo> result = messageRecordService.page(queryDto);

        // 列表页与对账页必须同源：都取「消费成功」那条，否则会出现列表显示失败、对账已成功的矛盾
        assertEquals(MessageConsumerStatus.CONSUMER_SUCCESS.getCode(), result.getList().get(0).getMessageConsumerStatus());
        assertEquals(3002L, result.getList().get(0).getMessageConsumerRecordId());
    }

    @Test
    void batchExecuteExceptionMessage_批量自愈重试_统计成功与失败数() {
        MessageProducerRecord record1 = producerRecord();
        record1.setMessageId(2001L);

        MessageProducerRecord record2 = producerRecord();
        record2.setMessageId(2002L);

        // 批量入口改为一次 IN 查询拿回全部记录（原来逐条 select），这里对应地 stub selectList
        when(messageProducerRecordMapper.selectList(any())).thenReturn(List.of(record1, record2));
        when(messageProducerRecordMapper.update(any(), any())).thenReturn(1);

        // 第一次成功，第二次抛异常
        when(exceptionMessageHandler.handle(record1)).thenReturn(true);
        when(exceptionMessageHandler.handle(record2)).thenThrow(new RuntimeException("MQ channel closed"));

        BatchExecuteExceptionMessageDto batchDto = new BatchExecuteExceptionMessageDto();
        batchDto.setMessageIdList(List.of(2001L, 2002L));

        BatchExecuteResultVo result = messageRecordService.batchExecuteExceptionMessage(batchDto);

        assertEquals(2, result.getTotalCount());
        assertEquals(1, result.getSuccessCount());
        assertEquals(1, result.getFailCount());
        assertEquals(List.of(2002L), result.getFailedMessageIds());
    }
}