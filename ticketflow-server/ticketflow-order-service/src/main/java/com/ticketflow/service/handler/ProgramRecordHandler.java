package com.ticketflow.service.handler;

import cn.hutool.core.collection.CollectionUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.service.domain.ProgramRecord;
import com.ticketflow.entity.Order;
import com.ticketflow.entity.OrderProgram;
import com.ticketflow.entity.OrderTicketUser;
import com.ticketflow.entity.OrderTicketUserRecord;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.service.enums.HandleStatus;
import com.ticketflow.enums.ReconciliationStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.OrderMapper;
import com.ticketflow.mapper.OrderProgramMapper;
import com.ticketflow.mapper.OrderTicketUserMapper;
import com.ticketflow.mapper.OrderTicketUserRecordMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.util.SplitUtil;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static com.ticketflow.constant.Constant.GLIDE_LINE;

/**
 * Redis-DB 对账流水处理器。
 * 定期将 Redis 中的操作记录写回 MySQL 并清除残留锁数据，
 * 确保极端故障下座位数据最终一致。
 *
 * 核心补偿逻辑：
 *   addCompensateRecord()  → 扫描未完成记录 → 补齐完整记录到 Redis
 *   modifyLockOccupySeat()  → 清理过期 lock 占位
 *   handOperateData()       → 将 Redis 中完整的操作记录落库
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProgramRecordHandler {

    /**
     * 对账归档流水保留时长（7 天）：防止 Redis noeviction 策略下已对账归档流水永久驻留撑爆内存。
     */
    private static final long PROGRAM_RECORD_FINISH_TTL_DAYS = 7L;

    private final RedisCache redisCache;
    private final OrderMapper orderMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;
    private final OrderTicketUserRecordMapper orderTicketUserRecordMapper;
    private final OrderProgramMapper orderProgramMapper;
    private final MeterRegistry meterRegistry;
    /**
     * DB 落库用显式事务模板：每次重试开启独立事务，且 sleep/重试都在事务外完成，
     * 不要用 @Transactional + 自调用递归 + 事务内 Thread.sleep 的写法：会长时间占用 Hikari 连接，
     * 且"失败后事务已 rollback-only、重试写不进去"。
     */
    private final TransactionTemplate transactionTemplate;
    /**
     * 向 redis 中添加补偿的记录，从未完成记录中转移到完整的记录。
     * 重试机制：最大 5 次，失败时 sleep(1s) 后重试（每次重试独立事务）。
     * */
    public void add(int retryCount, Long programId,
                    Map<String, ProgramRecord> completeRedisCordMap,
                    Map<String, String> totalProgramRecordMap) {
        int maxRetryCount = 5;
        int attempt = retryCount;
        while (true) {
            try {
                transactionTemplate.executeWithoutResult(status ->
                        doAdd(programId, completeRedisCordMap, totalProgramRecordMap));
                return;
            } catch (Exception e) {
                attempt++;
                log.warn("添加记录流水失败, programId:{}, attempt:{}, completeRedisCordMap:{}, totalProgramRecordMap:{}",
                        programId, attempt, completeRedisCordMap, totalProgramRecordMap, e);
                if (attempt > maxRetryCount) {
                    log.error("添加记录流水失败超过最大重试次数,retryCount:{} programId:{}", attempt, programId);
                    throw new TicketFlowFrameException(BaseCode.MAX_RETRY_COUNT);
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new TicketFlowFrameException(BaseCode.MAX_RETRY_COUNT);
                }
            }
        }
    }

    private void doAdd(Long programId,
                       Map<String, ProgramRecord> completeRedisCordMap,
                       Map<String, String> totalProgramRecordMap) {
        Set<String> keyList = new HashSet<>();
        //把数据库中的订单、购票人订单、购票人订单记录都修改成对账完成状态
        addKeyList(keyList, completeRedisCordMap);
        addKeyList(keyList, totalProgramRecordMap);
        for (final String key : keyList) {
            String[] split = SplitUtil.toSplit(key);
            // addKeyList 已经过滤过一次，这里再做一次防御：keyList 也可能来自其他调用方/历史数据。
            // 用 Long.valueOf 直接解析 null/空串会抛异常，整轮对账随之失败。
            if (split.length != 2 || !isPositiveLong(split[0]) || !isPositiveLong(split[1])) {
                recordInvalidKey(key, "doAdd");
                continue;
            }
            Long identifierId = Long.valueOf(split[0]);
            Long userId = Long.valueOf(split[1]);
            int result = updateDbOrderTicketUserRecordStatus(programId, identifierId, userId,
                    ReconciliationStatus.RECONCILIATION_SUCCESS);
            log.info("修改数据库记录流水成功, programId:{}, identifierId:{}, userId:{}, result:{}",
                    programId, identifierId, userId, result);
        }
        if (CollectionUtil.isNotEmpty(totalProgramRecordMap)) {
            // 从待对账流水（PROGRAM_RECORD）中删除
            redisCache.delForHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_RECORD, programId),
                    totalProgramRecordMap.keySet());
        }
        if (CollectionUtil.isNotEmpty(totalProgramRecordMap)) {
            //目前所有的记录添加到完成的记录中 key：记录类型_记录标识_用户id value：记录标识
            redisCache.putHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_RECORD_FINISH, programId),
                    totalProgramRecordMap, PROGRAM_RECORD_FINISH_TTL_DAYS, TimeUnit.DAYS);
        }
        if (CollectionUtil.isNotEmpty(completeRedisCordMap)) {
            //将新补充的记录添加到redis对比完成的记录中
            redisCache.putHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_RECORD_FINISH, programId),
                    completeRedisCordMap, PROGRAM_RECORD_FINISH_TTL_DAYS, TimeUnit.DAYS);
            log.info("添加记录流水成功, programId:{}, completeRedisCordMap:{}, totalProgramRecordMap:{}",
                    programId, completeRedisCordMap, totalProgramRecordMap);
        }
    }
    
    public void addKeyList(Set<String> keyList,Map<String,?> map){
        if (CollectionUtil.isEmpty(map)) {
            return;
        }
        for (final Entry<String, ?> entry : map.entrySet()) {
            String key = entry.getKey();
            // 正常键格式：记录类型_记录标识_用户id（三段，后两段必须是数字）。
            // 历史脏数据里存在 reduce_null_1 / reduce__1：直接按下标取值会抛
            // ArrayIndexOutOfBounds/NumberFormatException，把整轮对账打挂。
            String[] split = key == null ? new String[0] : SplitUtil.toSplit(key);
            if (split.length != 3 || !isPositiveLong(split[1]) || !isPositiveLong(split[2])) {
                recordInvalidKey(key, "addKeyList");
                continue;
            }
            keyList.add(split[1] + GLIDE_LINE + split[2]);
        }
    }

    private static boolean isPositiveLong(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        try {
            return Long.parseLong(value) > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * 非法键只跳过、不抛异常：对账的目标是把能对账的对掉，不能因为一条历史脏数据让整轮停摆。
     * 指标用于告警和人工核对这些被跳过的订单（它们不会再被自动标记为已对账）。
     */
    private void recordInvalidKey(String key, String source) {
        log.warn("跳过非法对账流水键 source : {} key : {}", source, key);
        BusinessMetrics.increment(meterRegistry, Metrics.RECONCILE_INVALID_KEY_TOTAL);
    }
    
    @Transactional(rollbackFor = Exception.class)
    public int updateDbOrderTicketUserRecordStatus(Long programId, Long identifierId, Long userId, ReconciliationStatus reconciliationStatus) {
        Order updateOrder = new Order();
        updateOrder.setReconciliationStatus(reconciliationStatus.getCode());
        // 先按条件更新订单，影响行数就是“本次是否有待对账订单”的判据；
        // 不再为了判断存在性先 selectList 一轮。
        int updatedOrders = orderMapper.update(updateOrder, Wrappers.lambdaUpdate(Order.class)
                .eq(Order::getProgramId, programId)
                .eq(Order::getIdentifierId, identifierId)
                .eq(Order::getUserId, userId)
                .eq(Order::getReconciliationStatus, ReconciliationStatus.RECONCILIATION_NO.getCode()));
        if (updatedOrders <= 0) {
            return 0;
        }
        List<Long> orderNumbers = orderMapper.selectList(Wrappers.lambdaQuery(Order.class)
                        .select(Order::getOrderNumber)
                        .eq(Order::getProgramId, programId)
                        .eq(Order::getIdentifierId, identifierId)
                        .eq(Order::getUserId, userId))
                .stream()
                .map(Order::getOrderNumber)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        if (CollectionUtil.isEmpty(orderNumbers)) {
            return 0;
        }
        // 同一 (programId, identifierId, userId) 可能命中多笔订单：
        // 子表更新必须覆盖全部 orderNumber，只更新首单会让其余订单的子表永远停留在未对账状态。
        //将购票人订单的对账状态更新为已对账
        OrderTicketUser updateOrderTicketUser = new OrderTicketUser();
        updateOrderTicketUser.setReconciliationStatus(reconciliationStatus.getCode());
        orderTicketUserMapper.update(updateOrderTicketUser,Wrappers.lambdaUpdate(OrderTicketUser.class)
                .in(OrderTicketUser::getOrderNumber, orderNumbers)
                .eq(OrderTicketUser::getReconciliationStatus, ReconciliationStatus.RECONCILIATION_NO.getCode()));
        //将订单节目的对账状态更新为已对账
        OrderProgram updateOrderProgram = new OrderProgram();
        updateOrderProgram.setHandleStatus(HandleStatus.YES_HANDLE.getCode());
        orderProgramMapper.update(updateOrderProgram,Wrappers.lambdaUpdate(OrderProgram.class)
                .in(OrderProgram::getOrderNumber, orderNumbers)
                .eq(OrderProgram::getHandleStatus, HandleStatus.NO_HANDLE.getCode())
                .eq(OrderProgram::getProgramId, programId));
        //将购票人订单记录的对账状态更新为已对账
        OrderTicketUserRecord updateOrderTicketUserRecord = new OrderTicketUserRecord();
        updateOrderTicketUserRecord.setReconciliationStatus(reconciliationStatus.getCode());
        return orderTicketUserRecordMapper.update(updateOrderTicketUserRecord,Wrappers.lambdaUpdate(OrderTicketUserRecord.class)
                .in(OrderTicketUserRecord::getOrderNumber, orderNumbers)
                .eq(OrderTicketUserRecord::getReconciliationStatus, ReconciliationStatus.RECONCILIATION_NO.getCode()));
    }
}
