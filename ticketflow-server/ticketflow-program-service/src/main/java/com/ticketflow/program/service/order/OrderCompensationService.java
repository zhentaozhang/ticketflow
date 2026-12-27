package com.ticketflow.program.service.order;

import com.ticketflow.program.service.program.ShowTimeService;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.program.cache.operate.ProgramCacheRollbackOperate;
import com.ticketflow.constant.AccountOrderCountScript;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.domain.DiscardOrder;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.program.dto.ProgramOrderCreateDto;
import com.ticketflow.program.entity.ProgramShowTime;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.DiscardOrderReason;
import com.ticketflow.enums.OrderVersion;
import com.ticketflow.contract.dto.OrderTicketUserCreateDto;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import io.micrometer.core.instrument.MeterRegistry;
import com.ticketflow.program.util.CacheTtlUtil;
import com.ticketflow.contract.vo.SeatVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 下单失败后的 Redis/限购补偿。
 * <p>
 * 补偿失败不能覆盖原始异常；需要人工的失败统一写入 DISCARD_ORDER，由对账任务重试。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCompensationService {

    private static final RedisScript<Long> SAFE_DECR_ACCOUNT_ORDER_COUNT_SCRIPT =
            new DefaultRedisScript<>(AccountOrderCountScript.SAFE_DECREMENT, Long.class);
    /** 节目派生缓存最短有效期：演出临近或时间查询失败时保底 30 分钟，避免缓存立刻过期反复重建。 */
    private static final long PROGRAM_HASH_MIN_EXPIRE_SECONDS = 1800L;
    private static final long PROGRAM_RECORD_RETAIN_SECONDS = 604800L;

    private final ProgramCacheRollbackOperate programCacheRollbackOperate;
    private final RedisCache redisCache;
    private final ShowTimeService showTimeService;
    private final MeterRegistry meterRegistry;

    /**
     * Lua 扣减成功后构建订单参数失败时的补偿：回滚 Redis 座位/余票（按取消语义）并回退单账号限购计数。
     * <p>
     * 回滚本身失败时写入 DISCARD_ORDER 留痕并标记节目待对账，由对账任务重试；补偿异常不向上抛出，
     * 避免掩盖原始失败原因。
     *
     * @param programOrderCreateDto 下单参数
     * @param purchaseSeatList      已锁定的座位列表
     * @param orderNumber           订单号
     * @param cause                 原始异常
     */
    public void rollbackAfterPostDeductFailure(ProgramOrderCreateDto programOrderCreateDto,
                                                List<SeatVo> purchaseSeatList,
                                                Long orderNumber,
                                                RuntimeException cause) {
        log.error("下单 Lua 扣减后构建订单参数失败，回滚 Redis 座位/余票 programId : {} userId : {} error : {}",
                programOrderCreateDto.getProgramId(), programOrderCreateDto.getUserId(),
                cause.getMessage(), cause);
        try {
            rollbackProgramCache(programOrderCreateDto.getProgramId(), orderNumber, purchaseSeatList,
                    OrderStatus.CANCEL);
            rollbackAccountLimit(programOrderCreateDto.getUserId(), programOrderCreateDto.getProgramId(),
                    purchaseSeatList.size());
        } catch (Exception rollbackEx) {
            // 回滚失败必须升级为可对账的留痕：只打日志等于「座位永锁 + 余票已扣」无人负责。
            // 这里刻意不构造 OrderCreateMq —— order-service 的补偿路径需要完整 MQ，缺字段会被误判成脏数据；
            // 写一条只带定位信息的 DISCARD 记录，由对账任务按节目重试回滚。
            log.error("下单 Lua 扣减后回滚失败 需人工处理 programId : {} userId : {} seatIds : {}",
                    programOrderCreateDto.getProgramId(), programOrderCreateDto.getUserId(),
                    purchaseSeatList.stream().map(SeatVo::getId).toList(), rollbackEx);
            writeRollbackFailureMarker(programOrderCreateDto.getProgramId(), orderNumber,
                    programOrderCreateDto.getUserId(), purchaseSeatList, rollbackEx);
        }
    }

    /**
     * 回滚失败留痕：写进 DISCARD_ORDER（与 consumer 侧丢弃共用同一条对账通道），
     * 由 ReconciliationTask 按节目重试 Redis 回滚。
     * <p>
     * 记录里带 orderNumber / seatIds / userId，足以让对账任务重放 rollbackProgramCache。
     */
    private void writeRollbackFailureMarker(Long programId, Long orderNumber, Long userId,
                                            List<SeatVo> seatVoList, Exception cause) {
        try {
            RedisKeyBuild discardKey = RedisKeyBuild.createRedisKey(RedisKeyManage.DISCARD_ORDER, programId);
            OrderCreateMq mq = new OrderCreateMq();
            mq.setOrderNumber(orderNumber);
            mq.setProgramId(programId);
            mq.setUserId(userId);
            mq.setOrderVersion(OrderVersion.V2_VERSION.getValue());
            mq.setOrderTicketUserCreateDtoList(seatVoList.stream().map(seat -> {
                OrderTicketUserCreateDto dto = new OrderTicketUserCreateDto();
                dto.setSeatId(seat.getId());
                dto.setTicketCategoryId(seat.getTicketCategoryId());
                dto.setTicketUserId(seat.getTicketUserId());
                dto.setUserId(userId);
                dto.setProgramId(programId);
                dto.setOrderNumber(orderNumber);
                return dto;
            }).toList());
            DiscardOrder discardOrder = new DiscardOrder(mq, DiscardOrderReason.ROLLBACK_FAIL.getCode(),
                    cause == null ? "rollback_failed" : String.valueOf(cause.getMessage()));
            redisCache.rightPushForList(discardKey, discardOrder);
            // 留痕保留 7 天，覆盖对账重试与人工排查窗口
            redisCache.expire(discardKey, 7, TimeUnit.DAYS);
            markProgramReconciliationDirty(programId);
            log.error("已写入 DISCARD_ORDER 等待对账重试回滚 programId : {} orderNumber : {}", programId, orderNumber);
        } catch (Exception writeException) {
            log.error("写入回滚失败留痕失败，需紧急人工处理 programId : {} orderNumber : {} seatIds : {}",
                    programId, orderNumber, seatVoList.stream().map(SeatVo::getId).toList(), writeException);
        }
    }

    /**
     * 回退单账号限购计数：Lua 安全递减（下限 0，保留原 TTL 或补 30 分钟）。
     * <p>
     * 参数非法直接返回；异常只记日志，不阻断补偿主流程。
     *
     * @param userId    用户 id
     * @param programId 节目 id
     * @param count     回退数量，必须大于 0
     */
    public void rollbackAccountLimit(Long userId, Long programId, int count) {
        if (userId == null || programId == null || count <= 0) {
            return;
        }
        try {
            RedisKeyBuild key = RedisKeyBuild.createRedisKey(
                    RedisKeyManage.ACCOUNT_ORDER_COUNT, userId, programId);
            redisCache.executeScript(SAFE_DECR_ACCOUNT_ORDER_COUNT_SCRIPT,
                    List.of(key.getRelKey()), String.valueOf(count));
        } catch (Exception e) {
            log.warn("回退单账号限购配额异常 userId:{} programId:{}", userId, programId, e);
        }
    }

    /**
     * 只有全部座位仍归本单时才允许即时回滚，避免误释放已被新订单锁定的座位。
     */
    public boolean seatsAllOwnedBy(Long orderNumber, Long programId, List<SeatVo> purchaseSeatVoList) {
        try {
            String expectedOwner = String.valueOf(orderNumber);
            Map<Long, List<SeatVo>> byCategory = purchaseSeatVoList.stream()
                    .filter(seat -> seat.getTicketCategoryId() != null)
                    .collect(Collectors.groupingBy(SeatVo::getTicketCategoryId));
            for (Map.Entry<Long, List<SeatVo>> entry : byCategory.entrySet()) {
                Long categoryId = entry.getKey();
                List<String> seatIds = entry.getValue().stream().map(SeatVo::getId)
                        .map(String::valueOf).toList();
                Map<String, String> denseMap = redisCache.multiGetForHashWithNulls(
                        RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_DENSE_INDEX, programId, categoryId),
                        seatIds, String.class);
                for (String seatId : seatIds) {
                    String dense = denseMap.get(seatId);
                    if (dense == null) {
                        return false;
                    }
                    String owner = redisCache.getForHash(RedisKeyBuild.createRedisKey(
                            RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER_CATEGORY, programId, categoryId),
                            dense, String.class);
                    if (!Objects.equals(expectedOwner, owner)) {
                        return false;
                    }
                }
            }
            return true;
        } catch (Exception e) {
            log.warn("查询座位锁定归属失败，跳过即时回滚 orderNumber : {}", orderNumber, e);
            return false;
        }
    }

    /**
     * 把丢弃订单写入该节目的 {@code DISCARD_ORDER} 列表（保留 7 天），并标记节目待对账。
     *
     * @param orderCreateMq 丢弃的建单消息
     * @param rollbackEx    触发丢弃的回滚异常
     */
    public void writeDiscardOrder(OrderCreateMq orderCreateMq, Exception rollbackEx) {
        RedisKeyBuild discardKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.DISCARD_ORDER, orderCreateMq.getProgramId());
        DiscardOrder discardOrder = new DiscardOrder(orderCreateMq,
                DiscardOrderReason.ROLLBACK_FAIL.getCode(), String.valueOf(rollbackEx.getMessage()));
        redisCache.rightPushForList(discardKey, discardOrder);
        // 留痕保留 7 天，覆盖对账重试与人工排查窗口
        redisCache.expire(discardKey, 7, TimeUnit.DAYS);
        markProgramReconciliationDirty(orderCreateMq.getProgramId());
    }

    /**
     * 在 {@code PROGRAM_RECONCILIATION_DIRTY} 中登记节目待对账标记（保留 7 天），供对账任务扫描。
     *
     * @param programId 节目 id，null 时忽略
     */
    public void markProgramReconciliationDirty(Long programId) {
        if (programId == null) {
            return;
        }
        try {
            // 待对账标记保留 7 天，覆盖对账任务周期
            redisCache.putHash(RedisKeyBuild.createRedisKey(
                            RedisKeyManage.PROGRAM_RECONCILIATION_DIRTY),
                    String.valueOf(programId), "1", 7, TimeUnit.DAYS);
        } catch (Exception e) {
            log.warn("登记待对账节目失败 programId : {}", programId, e);
        }
    }

    /**
     * 回滚 Redis 座位归属与余票（按取消语义）。
     * <p>
     * 仅允许 {@code orderStatus=CANCEL}；按票档分组后经 dense 索引把 {@code owner_cat} 归属本单的座位
     * 迁回可售位图并恢复余票（Lua 原子执行）。无有效密集下标或未迁移任何座位时记 skipped 指标；
     * 脚本缺失/异常抛 {@code CACHE_NOT_READY}，保留待对账。
     *
     * @param programId  节目 id
     * @param orderNumber 订单号
     * @param seatVoList 待回滚座位
     * @param orderStatus 目标语义，只接受 CANCEL
     * @throws TicketFlowFrameException 状态非取消语义或回滚脚本不可用
     */
    public void rollbackProgramCache(Long programId, Long orderNumber, List<SeatVo> seatVoList,
                                     OrderStatus orderStatus) {
        // 只允许按取消语义回滚，防止误用支付状态释放座位
        if (!Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode())) {
            throw new TicketFlowFrameException(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT);
        }
        Map<Long, List<SeatVo>> seatVoMap = seatVoList.stream()
                .filter(seat -> seat.getTicketCategoryId() != null)
                .collect(Collectors.groupingBy(SeatVo::getTicketCategoryId));
        JSONArray groups = new JSONArray();
        for (Map.Entry<Long, List<SeatVo>> entry : seatVoMap.entrySet()) {
            Long ticketCategoryId = entry.getKey();
            List<String> seatIds = entry.getValue().stream().map(SeatVo::getId)
                    .filter(Objects::nonNull).map(String::valueOf).distinct().toList();
            Map<String, String> denseMap;
            try {
                denseMap = redisCache.multiGetForHashWithNulls(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_DENSE_INDEX, programId, ticketCategoryId),
                        seatIds, String.class);
            } catch (Exception e) {
                log.warn("读取座位密集下标失败 programId : {} categoryId : {}", programId, ticketCategoryId, e);
                continue;
            }
            JSONArray indices = new JSONArray();
            for (String seatId : seatIds) {
                String dense = denseMap.get(seatId);
                if (dense != null) {
                    try {
                        indices.add(Integer.valueOf(dense));
                    } catch (NumberFormatException ignored) {
                        // 非法密集下标跳过
                    }
                }
            }
            if (indices.isEmpty()) {
                continue;
            }
            JSONObject group = new JSONObject();
            group.put("ownerCatKey", RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER_CATEGORY, programId, ticketCategoryId).getRelKey());
            group.put("availKey", RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, programId, ticketCategoryId).getRelKey());
            group.put("soldKey", RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP, programId, ticketCategoryId).getRelKey());
            group.put("remainKey", RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION, programId, ticketCategoryId).getRelKey());
            group.put("ticketCategoryId", String.valueOf(ticketCategoryId));
            group.put("indices", indices);
            groups.add(group);
        }
        if (groups.isEmpty()) {
            log.warn("座位回滚未迁移任何座位（无密集下标）programId : {} orderNumber : {}",
                    programId, orderNumber);
            BusinessMetrics.increment(meterRegistry, Metrics.ROLLBACK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SKIPPED);
            return;
        }
        List<String> keys = new ArrayList<>();
        keys.add("0");
        String[] data = new String[4];
        data[0] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION);
        data[1] = String.valueOf(programId);
        data[2] = String.valueOf(orderNumber);
        data[3] = JSON.toJSONString(groups);
        long migrated = programCacheRollbackOperate.rollback(keys, data);
        if (migrated < 0) {
            throw new TicketFlowFrameException(BaseCode.CACHE_NOT_READY.getCode(),
                    "座位回滚脚本未执行（脚本缺失或返回异常），保留待对账");
        }
        if (migrated == 0) {
            log.warn("座位回滚未迁移任何座位（owner 不匹配或缓存缺失）programId : {} orderNumber : {}",
                    programId, orderNumber);
            BusinessMetrics.increment(meterRegistry, Metrics.ROLLBACK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SKIPPED);
        } else {
            BusinessMetrics.increment(meterRegistry, Metrics.ROLLBACK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SUCCESS);
        }
    }



    private long resolveProgramHashExpireSeconds(Long programId) {
        try {
            ProgramShowTime programShowTime = showTimeService.getShowTime(programId);
            return Math.max(CacheTtlUtil.calculateExpireSeconds(programShowTime.getShowTime()),
                    PROGRAM_HASH_MIN_EXPIRE_SECONDS);
        } catch (Exception e) {
            log.warn("计算节目派生缓存有效期失败，回退最短安全值 programId : {}", programId, e);
            return PROGRAM_HASH_MIN_EXPIRE_SECONDS;
        }
    }
}
