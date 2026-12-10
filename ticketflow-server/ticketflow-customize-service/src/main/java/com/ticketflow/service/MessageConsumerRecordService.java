package com.ticketflow.service;


import com.ticketflow.toolkit.UidGenerator;
import lombok.RequiredArgsConstructor;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticketflow.dto.InsertMessageConsumerRecordDto;
import com.ticketflow.dto.MessageIdDto;
import com.ticketflow.dto.UpdateMessageConsumerRecordDto;
import com.ticketflow.entity.MessageConsumerRecord;
import com.ticketflow.enums.MessageConsumerStatus;
import com.ticketflow.enums.ReconciliationStatus;
import com.ticketflow.mapper.MessageConsumerRecordMapper;
import com.ticketflow.util.DateUtils;
import com.ticketflow.util.StringUtil;
import com.ticketflow.vo.MessageConsumerRecordVo;
import cn.hutool.core.bean.BeanUtil;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/**
 * 消息消费者记录服务——管理可靠消息的消费记录。
 *
 * 记录消息的消费状态、处理结果，
 * 幂等处理：同一消息 ID 不重复消费
 * <p>
 * 不继承 {@code ServiceImpl}：本类只用到 {@code updateById} 一个通用方法，
 * 继承会把 save/saveBatch/list/getOne/remove 等一整套 CRUD 摊到接口上，
 * 每个调用方都得判断"该用哪一个"，而这些方法在这里一次都没被用过。
 */
@Service
@RequiredArgsConstructor
public class MessageConsumerRecordService {

    private final UidGenerator uidGenerator;
    private final MessageConsumerRecordMapper messageConsumerRecordMapper;

    @Transactional(rollbackFor = Exception.class)
    public MessageConsumerRecordVo insertMessageConsumerRecord(InsertMessageConsumerRecordDto insertMessageConsumerRecordDto){
        MessageConsumerRecord messageConsumerRecord = new MessageConsumerRecord();
        // 六个业务字段与 DTO 同名同类型，一次拷贝带过来；下面只补服务端生成/默认的字段
        BeanUtil.copyProperties(insertMessageConsumerRecordDto, messageConsumerRecord);
        messageConsumerRecord.setId(uidGenerator.getUid());
        messageConsumerRecord.setMessageConsumerStatus(MessageConsumerStatus.UNCONSUMED.getCode());
        messageConsumerRecord.setMessageConsumerCount(1);
        messageConsumerRecord.setReconciliationStatus(ReconciliationStatus.RECONCILIATION_NO.getCode());
        messageConsumerRecord.setConsumerTime(DateUtils.now());
        messageConsumerRecordMapper.insert(messageConsumerRecord);
        MessageConsumerRecordVo messageConsumerRecordVo = new MessageConsumerRecordVo();
        BeanUtil.copyProperties(messageConsumerRecord, messageConsumerRecordVo);
        return messageConsumerRecordVo;
    }

    public MessageConsumerRecordVo getByMessageId(MessageIdDto messageIdDto) {
        LambdaQueryWrapper<MessageConsumerRecord> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(MessageConsumerRecord::getMessageId, messageIdDto.getMessageId())
                .orderByDesc(MessageConsumerRecord::getCreateTime)
                .orderByDesc(MessageConsumerRecord::getId)
                .last("limit 1");
        MessageConsumerRecord messageConsumerRecord = messageConsumerRecordMapper.selectOne(wrapper);
        if (Objects.isNull(messageConsumerRecord)) {
            return null;
        }
        MessageConsumerRecordVo messageConsumerRecordVo = new MessageConsumerRecordVo();
        BeanUtil.copyProperties(messageConsumerRecord, messageConsumerRecordVo);
        return messageConsumerRecordVo;
    }

    public Boolean updateMessageConsumerRecord(UpdateMessageConsumerRecordDto updateMessageConsumerRecordDto) {
        MessageConsumerRecord updateMessageConsumerRecord = new MessageConsumerRecord();
        BeanUtil.copyProperties(updateMessageConsumerRecordDto, updateMessageConsumerRecord);
        if (StringUtil.isEmpty(updateMessageConsumerRecord.getMessageContent())) {
            updateMessageConsumerRecord.setMessageContent(null);
        }
        if (StringUtil.isEmpty(updateMessageConsumerRecord.getMessageConsumerException())) {
            updateMessageConsumerRecord.setMessageConsumerException(null);
        }
        return messageConsumerRecordMapper.updateById(updateMessageConsumerRecord) > 0;
    }
}
