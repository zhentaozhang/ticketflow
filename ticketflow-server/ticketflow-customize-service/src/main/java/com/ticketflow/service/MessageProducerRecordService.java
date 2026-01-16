package com.ticketflow.service;


import com.ticketflow.toolkit.UidGenerator;
import lombok.RequiredArgsConstructor;
import com.ticketflow.dto.InsertMessageProducerRecordDto;
import com.ticketflow.dto.UpdateMessageProducerRecordDto;
import com.ticketflow.entity.MessageConsumerRecord;
import com.ticketflow.entity.MessageProducerRecord;
import com.ticketflow.enums.MessageSendStatus;
import com.ticketflow.enums.ReconciliationStatus;
import com.ticketflow.mapper.MessageConsumerRecordMapper;
import com.ticketflow.mapper.MessageProducerRecordMapper;
import com.ticketflow.util.DateUtils;
import com.ticketflow.util.StringUtil;
import com.ticketflow.vo.MessageProducerRecordVo;
import cn.hutool.core.bean.BeanUtil;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 消息生产者记录服务——管理可靠消息的发送记录。
 *
 * 记录消息的发送状态、重试次数，
 * 支持预插入、确认发送、状态更新等事务性操作
 * <p>
 * 不继承 {@code ServiceImpl}：本类只用到 {@code updateById}，
 * 继承会把整套 CRUD 摊到接口上，而这里一次都没用过那些方法。
 */
@Service
@RequiredArgsConstructor
public class MessageProducerRecordService {

    private final UidGenerator uidGenerator;
    private final MessageProducerRecordMapper messageProducerRecordMapper;
    private final MessageConsumerRecordMapper messageConsumerRecordMapper;

    @Transactional(rollbackFor = Exception.class)
    public MessageProducerRecordVo insertMessageProducerRecord(InsertMessageProducerRecordDto insertMessageProducerRecordDto) {
        MessageProducerRecord messageProducerRecord = new MessageProducerRecord();
        // 六个业务字段由 copyProperties 一次性带过来（DTO 与实体的同名同类型字段），不再逐字段重设
        BeanUtil.copyProperties(insertMessageProducerRecordDto, messageProducerRecord);
        messageProducerRecord.setId(uidGenerator.getUid());
        messageProducerRecord.setMessageSendStatus(MessageSendStatus.UNSENT.getCode());
        messageProducerRecord.setReconciliationStatus(ReconciliationStatus.RECONCILIATION_NO.getCode());
        messageProducerRecord.setSendTime(DateUtils.now());
        messageProducerRecordMapper.insert(messageProducerRecord);
        MessageProducerRecordVo messageProducerRecordVo = new MessageProducerRecordVo();
        BeanUtil.copyProperties(messageProducerRecord, messageProducerRecordVo);
        return messageProducerRecordVo;
    }

    public Boolean updateMessageProducerRecord(UpdateMessageProducerRecordDto updateMessageProducerRecordDto) {
        MessageProducerRecord updateMessageProducerRecord = new MessageProducerRecord();
        BeanUtil.copyProperties(updateMessageProducerRecordDto, updateMessageProducerRecord);
        if (StringUtil.isEmpty(updateMessageProducerRecord.getMessageContent())) {
            updateMessageProducerRecord.setMessageContent(null);
        }
        if (StringUtil.isEmpty(updateMessageProducerRecord.getMessageSendException())) {
            updateMessageProducerRecord.setMessageSendException(null);
        }
        return messageProducerRecordMapper.updateById(updateMessageProducerRecord) > 0;
    }

    @Transactional(rollbackFor = Exception.class)
    public void updateToReconciliationSuccess(MessageProducerRecord oldMessageProducerRecord, MessageConsumerRecord oldMessageConsumerRecord){
        MessageProducerRecord updateMessageProducerRecord = new MessageProducerRecord();
        updateMessageProducerRecord.setId(oldMessageProducerRecord.getId());
        updateMessageProducerRecord.setReconciliationStatus(ReconciliationStatus.RECONCILIATION_SUCCESS.getCode());
        messageProducerRecordMapper.updateById(updateMessageProducerRecord);
        MessageConsumerRecord updateMessageConsumerRecord = new MessageConsumerRecord();
        updateMessageConsumerRecord.setId(oldMessageConsumerRecord.getId());
        updateMessageConsumerRecord.setReconciliationStatus(ReconciliationStatus.RECONCILIATION_SUCCESS.getCode());
        messageConsumerRecordMapper.updateById(updateMessageConsumerRecord);
    }
}
