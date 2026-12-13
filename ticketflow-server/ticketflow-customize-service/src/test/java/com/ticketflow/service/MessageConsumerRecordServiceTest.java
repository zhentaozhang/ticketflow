package com.ticketflow.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ticketflow.dto.InsertMessageConsumerRecordDto;
import com.ticketflow.entity.MessageConsumerRecord;
import com.ticketflow.mapper.MessageConsumerRecordMapper;
import com.ticketflow.toolkit.UidGenerator;
import com.ticketflow.vo.MessageConsumerRecordVo;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 消费记录的唯一键语义：一个 messageId 只有一行，重试消费是累加而不是再插一行。
 * <p>
 * 这条约束是「同一消息的消费状态各处一致」的前提。以前 message_id 只有普通索引，
 * 同一 messageId 会留多行，而列表页、对账路径、按 messageId 查询三处各有一套取哪条的规则。
 */
@ExtendWith(MockitoExtension.class)
class MessageConsumerRecordServiceTest {

    @Mock
    private UidGenerator uidGenerator;

    @Mock
    private MessageConsumerRecordMapper messageConsumerRecordMapper;

    private MessageConsumerRecordService service;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""),
                MessageConsumerRecord.class);
    }

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        service = new MessageConsumerRecordService(uidGenerator, messageConsumerRecordMapper);
    }

    @Test
    @DisplayName("唯一键冲突时取已存在那行，且消费次数 +1")
    void duplicateKeyIncrementsConsumerCount() {
        when(uidGenerator.getUid()).thenReturn(1L);
        when(messageConsumerRecordMapper.insert(any(MessageConsumerRecord.class)))
                .thenThrow(new DuplicateKeyException("uk_message_consumer_record_message_id"));

        MessageConsumerRecord existing = new MessageConsumerRecord();
        existing.setId(9L);
        existing.setMessageId(100L);
        existing.setMessageConsumerCount(3);
        when(messageConsumerRecordMapper.selectOne(any())).thenReturn(existing);

        InsertMessageConsumerRecordDto dto = new InsertMessageConsumerRecordDto();
        dto.setMessageId(100L);

        MessageConsumerRecordVo vo = service.insertMessageConsumerRecord(dto);

        assertEquals(9L, vo.getId(), "必须复用已存在那一行，而不是再插一行");
        assertEquals(4, vo.getMessageConsumerCount(),
                "并发消费是又一次消费，次数必须 +1（原样返回会让两次消费只记成一次）");
        verify(messageConsumerRecordMapper).update(any(), any());
    }

    @Test
    @DisplayName("messageId 为 null 时直接返回，不查库")
    void selectByMessageIdReturnsNullForNullId() {
        // 先断言 null 入参：这是唯一能在纯单测里验证的分支（返回 null 的偶然性 vs 真的不查库）
        assertNull(service.selectByMessageId(null), "null 入参直接返回，不要发查询");
        verifyNoInteractions(messageConsumerRecordMapper);
        // 命中 miss 时同样返回 null，不能 NPE
        when(messageConsumerRecordMapper.selectOne(any())).thenReturn(null);
        assertNull(service.selectByMessageId(100L));
    }
}
