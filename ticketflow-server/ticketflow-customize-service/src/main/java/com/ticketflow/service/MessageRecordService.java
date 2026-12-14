package com.ticketflow.service;



import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollectionUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.dto.BatchExecuteExceptionMessageDto;
import com.ticketflow.dto.ExecuteExceptionMessageDto;
import com.ticketflow.dto.MessageRecordDto;
import com.ticketflow.entity.MessageConsumerRecord;
import com.ticketflow.entity.MessageProducerRecord;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.MessageConsumerStatus;
import com.ticketflow.enums.MessageSendStatus;
import com.ticketflow.enums.MessageType;
import com.ticketflow.enums.ReconciliationStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.MessageConsumerRecordMapper;
import com.ticketflow.mapper.MessageProducerRecordMapper;
import com.ticketflow.springcloud.page.PageUtil;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.page.PageVo;
import com.ticketflow.util.DateUtils;
import io.micrometer.core.instrument.MeterRegistry;

import com.ticketflow.vo.BatchExecuteResultVo;
import com.ticketflow.vo.MessageRecordVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;


import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 消息记录服务——可靠消息最终的查询/对账/异常处理层。
 *
 * 整合生产者消息和消费者消息，
 * 支持异常消息重试、执行异常处理方法、消息对账
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MessageRecordService {

    private static final int MAX_RECONCILIATION_ATTEMPTS = 3;

    /** 累计重试次数上限：与定时扫描的退避共用同一口径。 */
    private static final int MAX_RETRY_ATTEMPTS = 5;

    /** 对账失败后的回推分钟数：让"下一轮扫描"不要立刻再捞同一条。 */
    private static final int BACKOFF_MINUTES = 5;

    private final MessageProducerRecordMapper messageProducerRecordMapper;
    private final MessageConsumerRecordMapper messageConsumerRecordMapper;
    private final DelayOrderCancelExceptionMessageHandler exceptionMessageHandler;
    private final MessageProducerRecordService messageProducerRecordService;
    private final MeterRegistry meterRegistry;

    public PageVo<MessageRecordVo> page(MessageRecordDto messageRecordDto) {
        // 多维条件动态查询生产者消息记录（按发送时间倒序）
        LambdaQueryWrapper<MessageProducerRecord> queryWrapper = Wrappers.lambdaQuery(MessageProducerRecord.class)
                .eq(Objects.nonNull(messageRecordDto.getMessageBusinessesId()),
                        MessageProducerRecord::getMessageBusinessesId, messageRecordDto.getMessageBusinessesId())
                .eq(Objects.nonNull(messageRecordDto.getMessageType()),
                        MessageProducerRecord::getMessageType, messageRecordDto.getMessageType())
                .eq(Objects.nonNull(messageRecordDto.getMessageSendStatus()),
                        MessageProducerRecord::getMessageSendStatus, messageRecordDto.getMessageSendStatus())
                .eq(Objects.nonNull(messageRecordDto.getReconciliationStatus()),
                        MessageProducerRecord::getReconciliationStatus, messageRecordDto.getReconciliationStatus())
                .orderByDesc(MessageProducerRecord::getSendTime);

        IPage<MessageProducerRecord> messageProducerRecordPage =
                messageProducerRecordMapper.selectPage(PageUtil.getPageParams(messageRecordDto.getPageNumber(),
                        messageRecordDto.getPageSize()), queryWrapper);
        List<MessageProducerRecord> messageProducerRecordList = messageProducerRecordPage.getRecords();
        if (CollectionUtil.isEmpty(messageProducerRecordList)) {
            return new PageVo<>(messageProducerRecordPage.getCurrent(), messageProducerRecordPage.getSize(),
                    messageProducerRecordPage.getTotal(), Collections.emptyList());
        }
        // 关联查询消费者消息记录（通过 messageId 1:N 关联）。
        // 与对账路径共用同一套「挑哪条消费记录」的规则：原本这里用 (v1, v2) -> v2 直接取后写入的那条，
        // 而对账路径 preferDeliveredConsumerRecord 优先取「消费成功」的那条 —— 同一个 messageId
        // 在列表页和对账页会显示成两种状态，看到「消费失败」而实际已成功。
        Map<Long, MessageConsumerRecord> messageConsumerRecordMap =
                getMessageConsumerRecordMap(messageProducerRecordList.stream()
                        .map(MessageProducerRecord::getMessageId).toList());
        // 合并生产者+消费者信息：发送状态 / 消费状态 / 对账状态 / 异常信息
        return PageUtil.convertPage(messageProducerRecordPage, messageProducerRecord -> {
            MessageRecordVo messageRecordVo = new MessageRecordVo();
            BeanUtil.copyProperties(messageProducerRecord, messageRecordVo);
            messageRecordVo.setMessageProducerRecordId(messageProducerRecord.getId());
            messageRecordVo.setMessageTypeName(MessageType.getMsg(messageProducerRecord.getMessageType()));
            messageRecordVo.setMessageSendStatusName(MessageSendStatus.getMsg(messageProducerRecord.getMessageSendStatus()));
            messageRecordVo.setReconciliationStatusName(ReconciliationStatus.getMsg(messageProducerRecord.getReconciliationStatus()));
            MessageConsumerRecord messageConsumerRecord = messageConsumerRecordMap.get(messageProducerRecord.getMessageId());
            if (Objects.nonNull(messageConsumerRecord)) {
                messageRecordVo.setMessageConsumerRecordId(messageConsumerRecord.getId());
                messageRecordVo.setMessageConsumerException(messageConsumerRecord.getMessageConsumerException());
                messageRecordVo.setMessageConsumerStatus(messageConsumerRecord.getMessageConsumerStatus());
                messageRecordVo.setMessageConsumerStatusName(MessageConsumerStatus.getMsg(messageConsumerRecord.getMessageConsumerStatus()));
                messageRecordVo.setMessageConsumerCount(messageConsumerRecord.getMessageConsumerCount());
                messageRecordVo.setConsumerTime(messageConsumerRecord.getConsumerTime());
            }
            return messageRecordVo;
        });
    }

    public Boolean executeExceptionMessage(ExecuteExceptionMessageDto executeExceptionMessageDto) {
        LambdaQueryWrapper<MessageProducerRecord> wrapper = Wrappers.lambdaQuery(MessageProducerRecord.class);
        wrapper.eq(MessageProducerRecord::getMessageId, executeExceptionMessageDto.getMessageId());
        MessageProducerRecord existMessageProducerRecord = messageProducerRecordMapper.selectOne(wrapper);
        if (Objects.isNull(existMessageProducerRecord)) {
            throw new TicketFlowFrameException(BaseCode.MESSAGE_NOT_EXIST);
        }
        if (ReconciliationStatus.RECONCILIATION_SUCCESS.getCode().equals(existMessageProducerRecord.getReconciliationStatus())) {
            return true;
        }
        MessageType messageType = MessageType.getRc(existMessageProducerRecord.getMessageType());
        if (Objects.isNull(messageType)) {
            throw new TicketFlowFrameException(BaseCode.MESSAGE_TYPE_NOT_EXIST);
        }
        // 人工重投：把自动重投次数与退避时间清零，给这条消息重新 5 次机会。
        // 不清零的话，已转「对账有问题」的消息一进 handle 就直接再判一次上限、永远投不出去。
        //
        // 用 CAS 而不是 updateById：两人同时点"重投"会各投一次，同一条消息被投两遍。
        // 这里以读到的 retryCount 为条件，只有一个赢家能清零成功，输家按"已被他人处理"返回，
        // 不再重复投递。next_retry_time 清空属于同一状态推进，一并写在条件里。
        int resetRows = messageProducerRecordMapper.update(null, Wrappers.lambdaUpdate(MessageProducerRecord.class)
                .eq(MessageProducerRecord::getId, existMessageProducerRecord.getId())
                .eq(MessageProducerRecord::getRetryCount, existMessageProducerRecord.getRetryCount())
                .set(MessageProducerRecord::getRetryCount, 0)
                .set(MessageProducerRecord::getNextRetryTime, null));
        if (resetRows <= 0) {
            // 状态已被并发改动（另一个请求刚重投过，或自动重投刚好推了一轮）：不重复投递。
            log.info("消息已被并发重投，跳过 messageId : {}", executeExceptionMessageDto.getMessageId());
            return true;
        }
        existMessageProducerRecord.setRetryCount(0);
        existMessageProducerRecord.setNextRetryTime(null);
        return exceptionMessageHandler.handle(existMessageProducerRecord);
    }

    /**
     * 重投一条已从库里取出的记录（批量入口复用，不再二次查库）。
     * <p>
     * 语义与 {@link #executeExceptionMessage(ExecuteExceptionMessageDto)} 的"重投阶段"一致：
     * 已是终态（对账成功）直接返回成功、类型不合法抛错、否则 CAS 清零后投递。
     */
    private Boolean retryPreloadedRecord(MessageProducerRecord record) {
        if (ReconciliationStatus.RECONCILIATION_SUCCESS.getCode().equals(record.getReconciliationStatus())) {
            return true;
        }
        MessageType messageType = MessageType.getRc(record.getMessageType());
        if (Objects.isNull(messageType)) {
            throw new TicketFlowFrameException(BaseCode.MESSAGE_TYPE_NOT_EXIST);
        }
        int resetRows = messageProducerRecordMapper.update(null, Wrappers.lambdaUpdate(MessageProducerRecord.class)
                .eq(MessageProducerRecord::getId, record.getId())
                .eq(MessageProducerRecord::getRetryCount, record.getRetryCount())
                .set(MessageProducerRecord::getRetryCount, 0)
                .set(MessageProducerRecord::getNextRetryTime, null));
        if (resetRows <= 0) {
            log.info("消息已被并发重投，跳过 messageId : {}", record.getMessageId());
            return true;
        }
        record.setRetryCount(0);
        record.setNextRetryTime(null);
        return exceptionMessageHandler.handle(record);
    }

    /**
     * 批量重试死信/异常消息自愈。
     * <p>
     * 逐条独立：单条失败只计入 {@code failedIds}，不中断整批、也不回滚已成功的投递，
     * 调用方按返回的失败 id 重试即可；并发重投由 retryCount 的 CAS 去重，不会重复投递同一条。
     *
     * @param batchDto 待重投的消息ID列表
     * @return 批量执行结果汇总
     */
    public BatchExecuteResultVo batchExecuteExceptionMessage(BatchExecuteExceptionMessageDto batchDto) {
        if (Objects.isNull(batchDto) || CollectionUtil.isEmpty(batchDto.getMessageIdList())) {
            return BatchExecuteResultVo.builder()
                    .totalCount(0)
                    .successCount(0)
                    .failCount(0)
                    .failedMessageIds(Collections.emptyList())
                    .build();
        }
        // 先把这批记录一次查回来（一次 IN 查询），再逐条投递。
        // 原来每条都要 select 一次：200 条 = 200 次数据库往返，而这些往返全部发生在
        // 请求线程上。批量入口的瓶颈就是这些"只为拿一条记录"的查询，不是投递本身。
        List<Long> requestedIds = batchDto.getMessageIdList();
        Map<Long, MessageProducerRecord> recordMap = new HashMap<>(requestedIds.size());
        List<MessageProducerRecord> records = messageProducerRecordMapper.selectList(
                Wrappers.lambdaQuery(MessageProducerRecord.class)
                        .in(MessageProducerRecord::getMessageId, requestedIds));
        for (MessageProducerRecord record : records) {
            recordMap.put(record.getMessageId(), record);
        }

        int success = 0;
        int fail = 0;
        List<Long> failedIds = new ArrayList<>();
        for (Long messageId : requestedIds) {
            try {
                MessageProducerRecord preloaded = recordMap.get(messageId);
                if (Objects.isNull(preloaded)) {
                    log.warn("批量重投时消息不存在 messageId : {}", messageId);
                    fail++;
                    failedIds.add(messageId);
                    continue;
                }
                Boolean ok = retryPreloadedRecord(preloaded);
                if (Boolean.TRUE.equals(ok)) {
                    success++;
                } else {
                    fail++;
                    failedIds.add(messageId);
                }
            } catch (Exception e) {
                log.error("批量重试死信/异常消息失败 messageId: {}", messageId, e);
                fail++;
                failedIds.add(messageId);
            }
        }
        return BatchExecuteResultVo.builder()
                .totalCount(batchDto.getMessageIdList().size())
                .successCount(success)
                .failCount(fail)
                .failedMessageIds(failedIds)
                .build();
    }

    /**
     * 消息记录对账：把「已发送但没消费成功」和「已消费但没标记对账」两类记录收敛掉。
     * <p>
     * 由 {@code MessageRecordTask} 每分钟在分布式锁内调用。返回值只反映本轮是否整体跑完：
     * 单条重投失败不回滚已处理记录，只写入退避时间，由后续轮次继续；抛异常才返回 false，
     * 让调用方看到失败。
     */
    public Boolean executeReconciliationTask() {
        log.info("执行消息记录的对账任务");
        try {
            // 当前只有延迟订单取消一种消息类型，直接使用对应处理器
            List<MessageProducerRecord> noReconciliationMessageProducerRecordList =
                    exceptionMessageHandler.noReconciliationMessageProducerRecordList();
            if (CollectionUtil.isEmpty(noReconciliationMessageProducerRecordList)) {
                return true;
            }
            Map<Long, MessageConsumerRecord> messageConsumerRecordMap = getMessageConsumerRecordMap(noReconciliationMessageProducerRecordList.stream()
                    .map(MessageProducerRecord::getMessageId).toList());

            for (MessageProducerRecord messageProducerRecord : noReconciliationMessageProducerRecordList) {
                MessageConsumerRecord messageConsumerRecord =
                        messageConsumerRecordMap.get(messageProducerRecord.getMessageId());
                // 未消费或消费失败 → 重投（通过延迟订单取消处理器重新发送）
                if (Objects.isNull(messageConsumerRecord) ||
                        messageConsumerRecord.getMessageConsumerStatus().equals(MessageConsumerStatus.UNCONSUMED.getCode()) ||
                        messageConsumerRecord.getMessageConsumerStatus().equals(MessageConsumerStatus.CONSUMER_FAIL.getCode())) {
                    executeReconciliation(messageProducerRecord);
                } else {
                    // 消费成功 → 标记对账成功。消费成功本身就是消息已送达并被处理的证据。
                    Integer messageConsumerStatus = messageConsumerRecord.getMessageConsumerStatus();
                    if (messageConsumerStatus.equals(MessageConsumerStatus.CONSUMER_SUCCESS.getCode())) {
                        messageProducerRecordService.updateToReconciliationSuccess(messageProducerRecord, messageConsumerRecord);
                    }
                }
            }
        } catch (Exception e) {
            log.error("executeReconciliationTask error", e);
            BusinessMetrics.increment(meterRegistry, Metrics.MESSAGE_RECORD_TASK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_ERROR);
            // 返回 false：让调用方看到"这一轮没成"，而不是永远的成功
            return false;
        }
        BusinessMetrics.increment(meterRegistry, Metrics.MESSAGE_RECORD_TASK_TOTAL,
                Metrics.RESULT, Metrics.RESULT_SUCCESS);
        return true;
    }

    /**
     * 执行单条对账任务：失败立即重试，最多 {@link #MAX_RECONCILIATION_ATTEMPTS} 次。
     * <p>
     * 不 sleep：本方法跑在 BusinessThreadPool 里（MessageRecordTask 提交），
     * 睡眠只会占住池线程而不产生额外信息；同一分钟内的瞬时抖动靠立即重试覆盖，
     * 持续失败则由下一轮对账（每分钟一次）自然重来。
     */
    private void executeReconciliation(MessageProducerRecord messageProducerRecord) {
        Exception lastError = null;
        for (int attempt = 1; attempt <= MAX_RECONCILIATION_ATTEMPTS; attempt++) {
            try {
                exceptionMessageHandler.handle(messageProducerRecord);
                return;
            } catch (Exception e) {
                lastError = e;
                log.error("对账任务执行失败，第 {} 次重试 messageId : {}", attempt,
                        messageProducerRecord.getMessageId(), e);
            }
        }
        // 重试用尽必须留下痕迹：以前这里直接返回，reconciliation_status 仍是 NO、retry_count 不动，
        // 下一分钟立刻再捞同一条 —— 无限重投且没有任何计数能反映它。
        markReconciliationAttemptFailed(messageProducerRecord, lastError);
    }

    /**
     * 对账重试耗尽后的退避与转人工。
     * <p>
     * 用与 {@code handle()} 同一套"次数 + 下次时间"语义，让"定时扫描"和"对账"共享同一口径：
     * 超过上限才转 RECONCILIATION_FAIL，否则只是把下一次尝试往后推。
     */
    private void markReconciliationAttemptFailed(MessageProducerRecord messageProducerRecord, Exception cause) {
        try {
            int nextAttempt = (Objects.isNull(messageProducerRecord.getRetryCount())
                    ? 0 : messageProducerRecord.getRetryCount()) + MAX_RECONCILIATION_ATTEMPTS;
            MessageProducerRecord update = new MessageProducerRecord();
            update.setId(messageProducerRecord.getId());
            update.setRetryCount(nextAttempt);
            update.setMessageSendException(truncateException(cause));
            if (nextAttempt >= MAX_RETRY_ATTEMPTS) {
                update.setReconciliationStatus(ReconciliationStatus.RECONCILIATION_FAIL.getCode());
                BusinessMetrics.increment(meterRegistry, Metrics.MESSAGE_RECONCILE_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_DEAD);
                log.error("消息对账重试用尽，转人工处理 messageId : {} attempts : {}",
                        messageProducerRecord.getMessageId(), nextAttempt);
            } else {
                update.setNextRetryTime(DateUtils.addMinute(DateUtils.now(), BACKOFF_MINUTES));
                BusinessMetrics.increment(meterRegistry, Metrics.MESSAGE_RECONCILE_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_RETRY);
            }
            messageProducerRecordMapper.updateById(update);
        } catch (Exception e) {
            log.error("登记对账失败状态异常，需人工核对 messageId : {}",
                    messageProducerRecord.getMessageId(), e);
        }
    }

    private String truncateException(Exception cause) {
        if (Objects.isNull(cause) || Objects.isNull(cause.getMessage())) {
            return "reconcile_failed";
        }
        String message = cause.getMessage();
        return message.length() <= 500 ? message : message.substring(0, 500);
    }

    /**
     * 按 messageId 批量取消费记录。
     * <p>
     * {@code d_message_consumer_record} 上有 {@code uk_message_consumer_record_message_id} 唯一键，
     * 一个 messageId 只会有一行。这里刻意<b>不再</b>写 merge 函数去"挑一条更可信的"：
     * 那种"挑法"（成功优先 / id 更大优先）本身就是多行数据的产物，挑选规则一多，
     * 列表页与对账路径就会各显示一个答案。唯一键把它收敛成"取到哪条就是哪条"。
     * <p>
     * 仍然保留 merge 函数形态：唯一键在数据库上，代码不该假设它永远成立
     * （比如未来某个降级实现、或数据修复期间的临时多行）。冲突时取后出现的那条，
     * 与"最后一次写入即当前状态"一致。
     */
    private Map<Long, MessageConsumerRecord> getMessageConsumerRecordMap(List<Long> messageIdList){
        LambdaQueryWrapper<MessageConsumerRecord> messageConsumerRecordWrapper = Wrappers.lambdaQuery(MessageConsumerRecord.class);
        messageConsumerRecordWrapper.in(MessageConsumerRecord::getMessageId, messageIdList);
        List<MessageConsumerRecord> messageConsumerRecordList = messageConsumerRecordMapper.selectList(messageConsumerRecordWrapper);
        return messageConsumerRecordList.stream().collect(Collectors.toMap(
                MessageConsumerRecord::getMessageId,
                messageConsumerRecord -> messageConsumerRecord,
                (left, right) -> right));
    }
}