package com.ticketflow.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;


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
 * <p>
 * <b>一个 messageId 只有一行</b>：{@code d_message_consumer_record} 上有
 * {@code uk_message_consumer_record_message_id} 唯一键。这条约束是"同一消息的消费状态
 * 各处一致"的前提——以前只有普通索引，同一 messageId 重试消费会留下多行，
 * 而列表页、对账路径、按 messageId 查询三处各有一套"取哪条"的规则，
 * 于是同一个消息在三个界面上能显示成三种状态。
 * <p>
 * 重试消费时更新同一行（{@code message_consumer_count} 累加），而不是再插一行。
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

    /**
     * 写入消费记录（首次消费）。
     * <p>
     * 唯一键冲突说明这条消息已经被另一个线程/实例写过（同一条消息被并发消费）——
     * 那不是错误，取已存在的那行返回，让调用方继续走"重试累加"的分支。
     */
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
        try {
            messageConsumerRecordMapper.insert(messageConsumerRecord);
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            MessageConsumerRecord existing = selectByMessageId(messageConsumerRecord.getMessageId());
            if (Objects.isNull(existing)) {
                // 唯一键冲突却查不到行：事务可见性问题，不能静默返回 null
                throw duplicate;
            }
            BeanUtil.copyProperties(existing, messageConsumerRecord);
            // 冲突意味着"这条消息已经被另一个处理者写过一次"，本次是又一次消费。
            // 直接把 existing 的 count 原样返回会让调用方少记一次（两次消费只记成 1 次），
            // 所以这里 +1，并把 +1 后的值一并落到库里。
            int consumedTimes = (Objects.isNull(existing.getMessageConsumerCount())
                    ? 0 : existing.getMessageConsumerCount()) + 1;
            messageConsumerRecord.setMessageConsumerCount(consumedTimes);
            messageConsumerRecordMapper.update(null, Wrappers.lambdaUpdate(MessageConsumerRecord.class)
                    .eq(MessageConsumerRecord::getMessageId, existing.getMessageId())
                    .set(MessageConsumerRecord::getMessageConsumerCount, consumedTimes));
        }
        MessageConsumerRecordVo messageConsumerRecordVo = new MessageConsumerRecordVo();
        BeanUtil.copyProperties(messageConsumerRecord, messageConsumerRecordVo);
        return messageConsumerRecordVo;
    }

    /**
     * 按 messageId 取唯一那行。
     * <p>
     * 唯一键保证结果只有一条，因此不再需要 {@code order by create_time desc limit 1}
     * 那种"猜哪条更可信"的写法——那种写法在多行数据存在时会让本方法与列表页/对账路径
     * 给出不同答案。
     */
    public MessageConsumerRecordVo getByMessageId(MessageIdDto messageIdDto) {
        MessageConsumerRecord messageConsumerRecord = selectByMessageId(messageIdDto.getMessageId());
        if (Objects.isNull(messageConsumerRecord)) {
            return null;
        }
        MessageConsumerRecordVo messageConsumerRecordVo = new MessageConsumerRecordVo();
        BeanUtil.copyProperties(messageConsumerRecord, messageConsumerRecordVo);
        return messageConsumerRecordVo;
    }

    /**
     * 唯一的"按 messageId 取记录"入口：列表页、对账路径、按 id 查询都走这里。
     */
    public MessageConsumerRecord selectByMessageId(Long messageId) {
        if (Objects.isNull(messageId)) {
            return null;
        }
        LambdaQueryWrapper<MessageConsumerRecord> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(MessageConsumerRecord::getMessageId, messageId);
        return messageConsumerRecordMapper.selectOne(wrapper);
    }

    /**
     * 更新消费记录。
     * <p>
     * 与生产者侧同理：{@code update-strategy=NOT_NULL} 会忽略实体里的 null，
     * "清空异常信息"必须显式 {@code set(field, null)} 才生效。
     */
    public Boolean updateMessageConsumerRecord(UpdateMessageConsumerRecordDto updateMessageConsumerRecordDto) {
        MessageConsumerRecord updateMessageConsumerRecord = new MessageConsumerRecord();
        BeanUtil.copyProperties(updateMessageConsumerRecordDto, updateMessageConsumerRecord);
        LambdaUpdateWrapper<MessageConsumerRecord> updateWrapper =
                Wrappers.lambdaUpdate(MessageConsumerRecord.class)
                        .eq(MessageConsumerRecord::getId, updateMessageConsumerRecord.getId());
        if (StringUtil.isEmpty(updateMessageConsumerRecord.getMessageContent())) {
            updateMessageConsumerRecord.setMessageContent(null);
            updateWrapper.set(MessageConsumerRecord::getMessageContent, null);
        }
        if (StringUtil.isEmpty(updateMessageConsumerRecord.getMessageConsumerException())) {
            updateMessageConsumerRecord.setMessageConsumerException(null);
            updateWrapper.set(MessageConsumerRecord::getMessageConsumerException, null);
        }
        return messageConsumerRecordMapper.update(updateMessageConsumerRecord, updateWrapper) > 0;
    }
}
