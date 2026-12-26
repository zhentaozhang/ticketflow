package com.ticketflow.order.service.order;

import cn.hutool.core.bean.BeanUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.extension.toolkit.SqlHelper;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.contract.domain.InventoryProjectionEvent;
import com.ticketflow.contract.dto.OrderTicketUserCreateDto;
import com.ticketflow.contract.dto.TicketCategoryCountDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderProgram;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.order.entity.OrderTicketUserRecord;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.RecordType;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderProgramMapper;
import com.ticketflow.order.mapper.ProgramSyncMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import com.ticketflow.order.mapper.OrderTicketUserRecordMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.order.domain.BatchCreateResult;
import com.ticketflow.order.domain.SeatIdAndTicketUserIdDomain;
import com.ticketflow.shardingsphere.ShardingGeneUtils;
import com.ticketflow.idgenerator.UidGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.ibatis.logging.Log;
import org.apache.ibatis.logging.LogFactory;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Kafka 按分片微批建单：
 * 同批消息按 orderNumber 基因拆到 ds_0 / ds_1，每组在单物理库本地事务内批量落库并写 LOCK outbox，
 * 提交后再批量发送节目库存投影事件；发送失败的 outbox 留给定时任务兜底。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BatchCreateService {

    private static final Log MYBATIS_LOG = LogFactory.getLog(BatchCreateService.class);

    /** 单批固定上限，避免多值 INSERT 超过 max_allowed_packet。 */
    public static final int BATCH_SIZE = 200;

    /** 分片拓扑（与 shardingsphere-order-*.yaml 保持一致）：物理库数 × 表数，用于计算 orderNumber 的路由基因。 */
    @Value("${ticketflow.shardingsphere.order.database-count:2}")
    private int databaseShardCount = 2;
    @Value("${ticketflow.shardingsphere.order.table-count:8}")
    private int tableShardCount = 8;
    /** 批量投递投影事件最多等 1 秒 ack，超时的 outbox 留给定时任务补发。 */
    private static final long KAFKA_ACK_WAIT_MS = 1000L;

    private final UidGenerator uidGenerator;
    private final OrderMapper orderMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;
    private final OrderTicketUserRecordMapper orderTicketUserRecordMapper;
    private final OrderProgramMapper orderProgramMapper;
    private final ProgramSyncMapper programSyncMapper;
    private final RedisCache redisCache;
    private final TransactionTemplate transactionTemplate;
    private final SqlSessionFactory sqlSessionFactory;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ProgramCacheReverseService programCacheReverseService;

    @Value("${ticketflow.order.inventory-projection-topic:ticketflow-program_inventory_projection}")
    private String inventoryProjectionTopic = "ticketflow-program_inventory_projection";

    /** 极端积压延迟落库时，超过支付窗口的订单直接以 CANCEL 终态落库并投递释放事件。 */
    @Value("${ticketflow.order.cancel-window-ms:120000}")
    private long cancelWindowMs = 120_000L;

    /**
     * 批量建单入口：批内按 orderNumber 去重，再按物理库分组执行。
     */
    public BatchCreateResult createBatch(List<OrderCreateMq> messages) {
        BatchCreateResult result = new BatchCreateResult();
        if (messages == null || messages.isEmpty()) {
            return result;
        }
        LinkedHashMap<Long, OrderCreateMq> deduped = new LinkedHashMap<>();
        for (OrderCreateMq message : messages) {
            if (message == null || message.getOrderNumber() == null) {
                continue;
            }
            deduped.putIfAbsent(message.getOrderNumber(), message);
        }
        List<OrderCreateMq> uniqueMessages = new ArrayList<>(deduped.values());
        List<InventoryProjectionEvent> eventsToPublish = new ArrayList<>();
        List<Long> createdOrderNumbers = new ArrayList<>();
        Map<Long, Long> persistedByProgram = new LinkedHashMap<>();
        List<OrderCreateMq> expiredOrders = new ArrayList<>();

        for (int from = 0; from < uniqueMessages.size(); from += BATCH_SIZE) {
            List<OrderCreateMq> chunk = uniqueMessages.subList(from, Math.min(from + BATCH_SIZE, uniqueMessages.size()));
            Map<Long, List<OrderCreateMq>> byDatabase = chunk.stream().collect(Collectors.groupingBy(
                    message -> ShardingGeneUtils.databaseIndex(
                            databaseShardCount, message.getOrderNumber(), tableShardCount),
                    LinkedHashMap::new,
                    Collectors.toList()));
            for (List<OrderCreateMq> group : byDatabase.values()) {
                GroupOutcome outcome;
                try {
                    outcome = transactionTemplate.execute(status -> persistGroup(group));
                } catch (RuntimeException e) {
                    if (!isDuplicateKey(e)) {
                        throw e;
                    }
                    // 极端并发重投触发唯一键冲突：退化为逐单幂等落库，绝不拖垮整批
                    outcome = persistSingleFallback(group);
                }
                if (outcome == null) {
                    continue;
                }
                outcome.createdNumbers().forEach(result::addCreated);
                outcome.duplicateNumbers().forEach(result::addDuplicate);
                createdOrderNumbers.addAll(outcome.createdNumbers());
                for (Long createdOrderNumber : outcome.createdNumbers()) {
                    OrderCreateMq createdMessage = deduped.get(createdOrderNumber);
                    if (createdMessage != null && createdMessage.getProgramId() != null) {
                        persistedByProgram.merge(createdMessage.getProgramId(), 1L, Long::sum);
                    }
                }
                eventsToPublish.addAll(outcome.events());
                expiredOrders.addAll(outcome.expiredMessages());
            }
        }

        publishEvents(eventsToPublish);
        markOrderMqReady(createdOrderNumbers);
        recordPersisted(persistedByProgram);
        // 过期落库订单（落库即 CANCEL）：事务提交后回补 Redis 座位/余票与限购计数
        rollbackExpiredOrders(expiredOrders);
        return result;
    }

    private GroupOutcome persistGroup(List<OrderCreateMq> group) {
        List<Long> orderNumbers = group.stream().map(OrderCreateMq::getOrderNumber).toList();
        Set<Long> existing = new HashSet<>(orderMapper.selectExistingOrderNumbers(orderNumbers));
        List<Long> duplicateNumbers = orderNumbers.stream().filter(existing::contains).toList();
        List<OrderCreateMq> toCreate = group.stream()
                .filter(message -> !existing.contains(message.getOrderNumber()))
                .toList();
        if (toCreate.isEmpty()) {
            return new GroupOutcome(List.of(), duplicateNumbers, List.of(), List.of());
        }

        List<Order> orders = new ArrayList<>(toCreate.size());
        List<OrderTicketUser> ticketUsers = new ArrayList<>(toCreate.size());
        List<OrderTicketUserRecord> ticketUserRecords = new ArrayList<>(toCreate.size());
        List<OrderProgram> orderPrograms = new ArrayList<>(toCreate.size());
        List<SyncEntry> syncEntries = new ArrayList<>(toCreate.size());
        List<InventoryProjectionEvent> events = new ArrayList<>(toCreate.size());
        List<Long> createdNumbers = new ArrayList<>(toCreate.size());
        List<OrderCreateMq> expiredMessages = new ArrayList<>();

        long nowMs = System.currentTimeMillis();
        Date now = new Date(nowMs);
        for (OrderCreateMq message : toCreate) {
            Order order = new Order();
            BeanUtil.copyProperties(message, order);
            order.setId(uidGenerator.getUid());
            order.setDistributionMode("电子票");
            order.setTakeTicketMode("请使用购票人身份证直接入场");
            long createTimeMs = message.getCreateOrderTime() == null
                    ? nowMs : message.getCreateOrderTime().getTime();
            // 极端积压超过支付窗口的订单直接以 CANCEL 终态落库，投影事件按释放处理，回补 Redis 已扣座位
            boolean expired = cancelWindowMs > 0 && nowMs - createTimeMs >= cancelWindowMs;
            if (expired) {
                order.setOrderStatus(OrderStatus.CANCEL.getCode());
                order.setCancelOrderTime(now);
                expiredMessages.add(message);
            }
            orders.add(order);

            List<OrderTicketUserCreateDto> dtoList = message.getOrderTicketUserCreateDtoList() == null
                    ? List.of() : message.getOrderTicketUserCreateDtoList();
            for (OrderTicketUserCreateDto dto : dtoList) {
                OrderTicketUser ticketUser = new OrderTicketUser();
                BeanUtil.copyProperties(dto, ticketUser);
                ticketUser.setId(uidGenerator.getUid());
                if (expired) {
                    ticketUser.setOrderStatus(OrderStatus.CANCEL.getCode());
                    ticketUser.setCancelOrderTime(now);
                }
                ticketUsers.add(ticketUser);

                OrderTicketUserRecord record = new OrderTicketUserRecord();
                BeanUtil.copyProperties(dto, record);
                record.setIdentifierId(message.getIdentifierId());
                record.setTicketUserOrderId(ticketUser.getId());
                record.setRecordTypeCode(RecordType.REDUCE.getCode());
                ticketUserRecords.add(record);
            }

            OrderProgram orderProgram = new OrderProgram();
            orderProgram.setId(uidGenerator.getUid());
            orderProgram.setProgramId(order.getProgramId());
            orderProgram.setOrderNumber(order.getOrderNumber());
            orderProgram.setIdentifierId(order.getIdentifierId());
            orderPrograms.add(orderProgram);

            InventoryProjectionEvent event = buildLockEvent(message, dtoList, nowMs, expired);
            events.add(event);
            syncEntries.add(new SyncEntry(message.getOrderNumber(), now, JSON.toJSONString(event)));
            createdNumbers.add(message.getOrderNumber());
        }

        batchInsertOrders(orders);
        batchInsertTicketUsers(ticketUsers);
        batchInsertTicketUserRecords(ticketUserRecords);
        batchInsertOrderPrograms(orderPrograms);
        batchInsertSyncEntries(syncEntries);
        return new GroupOutcome(createdNumbers, duplicateNumbers, events, expiredMessages);
    }

    private GroupOutcome persistSingleFallback(List<OrderCreateMq> group) {
        List<Long> created = new ArrayList<>();
        List<Long> duplicates = new ArrayList<>();
        List<InventoryProjectionEvent> events = new ArrayList<>();
        List<OrderCreateMq> expiredMessages = new ArrayList<>();
        for (OrderCreateMq message : group) {
            try {
                GroupOutcome single = transactionTemplate.execute(status -> persistGroup(List.of(message)));
                if (single != null) {
                    created.addAll(single.createdNumbers());
                    duplicates.addAll(single.duplicateNumbers());
                    events.addAll(single.events());
                    expiredMessages.addAll(single.expiredMessages());
                }
            } catch (RuntimeException e) {
                if (isDuplicateKey(e)) {
                    duplicates.add(message.getOrderNumber());
                    continue;
                }
                throw e;
            }
        }
        return new GroupOutcome(created, duplicates, events, expiredMessages);
    }

    private InventoryProjectionEvent buildLockEvent(OrderCreateMq message,
                                                           List<OrderTicketUserCreateDto> dtoList,
                                                           long nowMs,
                                                           boolean expired) {
        InventoryProjectionEvent event = new InventoryProjectionEvent();
        event.setOrderNumber(message.getOrderNumber());
        event.setProgramId(message.getProgramId());
        event.setTargetLockStatus(expired
                ? InventoryProjectionEvent.LOCK_STATUS_RELEASED
                : InventoryProjectionEvent.LOCK_STATUS_LOCKED);
        event.setOperateOrderStatus(expired ? OrderStatus.CANCEL.getCode() : OrderStatus.NO_PAY.getCode());
        event.setSeatIds(dtoList.stream().map(OrderTicketUserCreateDto::getSeatId).toList());
        Map<Long, Long> countMap = dtoList.stream().collect(Collectors.groupingBy(
                OrderTicketUserCreateDto::getTicketCategoryId, Collectors.counting()));
        event.setCategoryCounts(countMap.entrySet().stream()
                .map(entry -> new TicketCategoryCountDto(entry.getKey(), entry.getValue()))
                .toList());
        event.setEventTimeMs(nowMs);
        return event;
    }

    private void batchInsertOrders(List<Order> orders) {
        if (orders.isEmpty()) {
            return;
        }
        SqlHelper.executeBatch(sqlSessionFactory, MYBATIS_LOG, orders, BATCH_SIZE, (session, entity) ->
                session.getMapper(OrderMapper.class).insert(entity));
    }

    private void batchInsertTicketUsers(List<OrderTicketUser> ticketUsers) {
        if (ticketUsers.isEmpty()) {
            return;
        }
        SqlHelper.executeBatch(sqlSessionFactory, MYBATIS_LOG, ticketUsers, BATCH_SIZE, (session, entity) ->
                session.getMapper(OrderTicketUserMapper.class).insert(entity));
    }

    private void batchInsertTicketUserRecords(List<OrderTicketUserRecord> records) {
        if (records.isEmpty()) {
            return;
        }
        SqlHelper.executeBatch(sqlSessionFactory, MYBATIS_LOG, records, BATCH_SIZE, (session, entity) ->
                session.getMapper(OrderTicketUserRecordMapper.class).insert(entity));
    }

    private void batchInsertOrderPrograms(List<OrderProgram> orderPrograms) {
        if (orderPrograms.isEmpty()) {
            return;
        }
        SqlHelper.executeBatch(sqlSessionFactory, MYBATIS_LOG, orderPrograms, BATCH_SIZE, (session, entity) ->
                session.getMapper(OrderProgramMapper.class).insert(entity));
    }

    private void batchInsertSyncEntries(List<SyncEntry> syncEntries) {
        if (syncEntries.isEmpty()) {
            return;
        }
        SqlHelper.executeBatch(sqlSessionFactory, MYBATIS_LOG, syncEntries, BATCH_SIZE, (session, entity) ->
                session.getMapper(ProgramSyncMapper.class)
                        .enqueue(entity.orderNumber(), entity.nextTime(), entity.payload()));
    }

    private void publishEvents(List<InventoryProjectionEvent> events) {
        if (events.isEmpty()) {
            return;
        }
        List<CompletableFuture<?>> futures = new ArrayList<>(events.size());
        for (InventoryProjectionEvent event : events) {
            try {
                // 以 programId 为 key，保证同节目事件进入同一分区按序投影
                futures.add(kafkaTemplate.send(inventoryProjectionTopic,
                        String.valueOf(event.getProgramId()), JSON.toJSONString(event)));
            } catch (Exception e) {
                futures.add(CompletableFuture.failedFuture(e));
            }
        }
        long deadline = System.currentTimeMillis() + KAFKA_ACK_WAIT_MS;
        List<Long> sentOrderNumbers = new ArrayList<>();
        for (int i = 0; i < events.size(); i++) {
            CompletableFuture<?> future = futures.get(i);
            long remaining = deadline - System.currentTimeMillis();
            try {
                if (remaining > 0) {
                    future.get(remaining, TimeUnit.MILLISECONDS);
                } else if (!future.isDone()) {
                    continue;
                } else {
                    future.get();
                }
                sentOrderNumbers.add(events.get(i).getOrderNumber());
            } catch (Exception e) {
                log.warn("库存投影事件发送失败，保留 outbox 待定时任务补发 orderNumber : {}",
                        events.get(i).getOrderNumber(), e);
            }
        }
        if (!sentOrderNumbers.isEmpty()) {
            try {
                programSyncMapper.markDoneBatch(sentOrderNumbers);
            } catch (Exception e) {
                log.warn("标记 outbox 已发送失败，后续由定时任务幂等补发", e);
            }
        }
    }

    /** 写 ORDER_MQ 成功标记：查询与补偿先看这个标记，命中即知订单已落库。 */
    private void markOrderMqReady(List<Long> createdOrderNumbers) {
        if (createdOrderNumbers.isEmpty()) {
            return;
        }
        Map<RedisKeyBuild, Object> keyValues = new LinkedHashMap<>();
        for (Long orderNumber : createdOrderNumbers) {
            keyValues.put(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_MQ, orderNumber),
                    String.valueOf(orderNumber));
        }
        try {
            // 标记保留 10 分钟，覆盖消费查询与补偿窗口
            redisCache.setBatch(keyValues, 10, TimeUnit.MINUTES);
        } catch (Exception e) {
            log.warn("写入 ORDER_MQ 成功标记失败 count : {}", createdOrderNumbers.size(), e);
        }
    }

    /** 按节目累加已落库水位，供排队室 AIMD 计算在途量。 */
    private void recordPersisted(Map<Long, Long> persistedByProgram) {
        if (persistedByProgram == null || persistedByProgram.isEmpty()) {
            return;
        }
        for (Map.Entry<Long, Long> entry : persistedByProgram.entrySet()) {
            if (entry.getValue() == null || entry.getValue() <= 0) {
                continue;
            }
            try {
                redisCache.increment(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.ORDER_PERSISTED_SEQ, entry.getKey()), entry.getValue());
            } catch (Exception e) {
                log.debug("累加已落库水位失败 programId : {} count : {}", entry.getKey(), entry.getValue(), e);
            }
        }
    }

    private boolean isDuplicateKey(Throwable throwable) {
        Throwable current = throwable;
        while (Objects.nonNull(current)) {
            if (current instanceof DuplicateKeyException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 过期落库订单回补：落库即 CANCEL 的订单没有走正常取消链路，
     * 需在事务提交后补做 Redis 座位/余票回滚（并触发暗池撮合）与限购计数回退，否则座位与额度永久泄漏。
     */
    private void rollbackExpiredOrders(List<OrderCreateMq> expiredMessages) {
        if (expiredMessages == null || expiredMessages.isEmpty()) {
            return;
        }
        for (OrderCreateMq message : expiredMessages) {
            try {
                List<OrderTicketUserCreateDto> dtoList = message.getOrderTicketUserCreateDtoList() == null
                        ? List.of() : message.getOrderTicketUserCreateDtoList();
                Map<Long, List<Long>> seatMap = new LinkedHashMap<>();
                List<SeatIdAndTicketUserIdDomain> seatUserPairs = new ArrayList<>();
                for (OrderTicketUserCreateDto dto : dtoList) {
                    if (dto.getTicketCategoryId() == null || dto.getSeatId() == null) {
                        continue;
                    }
                    seatMap.computeIfAbsent(dto.getTicketCategoryId(), key -> new ArrayList<>()).add(dto.getSeatId());
                    seatUserPairs.add(new SeatIdAndTicketUserIdDomain(dto.getSeatId(), dto.getTicketUserId()));
                }
                if (seatMap.isEmpty()) {
                    continue;
                }
                programCacheReverseService.convergeProgramCache(message.getProgramId(), message.getOrderNumber(),
                        seatMap, OrderStatus.CANCEL, message.getIdentifierId(), message.getUserId(), seatUserPairs);
                int seatCount = seatMap.values().stream().mapToInt(List::size).sum();
                programCacheReverseService.safeRollbackAccountOrderCount(
                        message.getUserId(), message.getProgramId(), seatCount);
            } catch (Exception e) {
                log.error("过期落库订单回补 Redis/限购失败，需人工核对 orderNumber : {}", message.getOrderNumber(), e);
            }
        }
    }

    private record GroupOutcome(List<Long> createdNumbers,
                                List<Long> duplicateNumbers,
                                List<InventoryProjectionEvent> events,
                                List<OrderCreateMq> expiredMessages) {
    }

    private record SyncEntry(Long orderNumber, Date nextTime, String payload) {
    }
}
