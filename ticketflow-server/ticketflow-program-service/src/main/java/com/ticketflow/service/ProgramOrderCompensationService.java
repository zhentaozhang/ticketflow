package com.ticketflow.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.cache.ProgramCacheRollbackOperate;
import com.ticketflow.constant.AccountOrderCountScript;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.domain.DiscardOrder;
import com.ticketflow.domain.LuaSeat;
import com.ticketflow.domain.OrderCreateMq;
import com.ticketflow.dto.ProgramOrderCreateDto;
import com.ticketflow.entity.ProgramShowTime;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.DiscardOrderReason;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.dto.OrderTicketUserCreateDto;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import io.micrometer.core.instrument.MeterRegistry;
import com.ticketflow.util.CacheTtlUtil;
import com.ticketflow.vo.SeatVo;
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
public class ProgramOrderCompensationService {

    private static final RedisScript<Long> SAFE_DECR_ACCOUNT_ORDER_COUNT_SCRIPT =
            new DefaultRedisScript<>(AccountOrderCountScript.SAFE_DECREMENT, Long.class);
    private static final long PROGRAM_HASH_MIN_EXPIRE_SECONDS = 1800L;
    private static final long PROGRAM_RECORD_RETAIN_SECONDS = 604800L;

    private final ProgramCacheRollbackOperate programCacheRollbackOperate;
    private final RedisCache redisCache;
    private final ProgramShowTimeService programShowTimeService;
    private final MeterRegistry meterRegistry;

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
            // 改为写一条只带定位信息的 DISCARD 记录，由对账任务按节目重试回滚。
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
            mq.setOrderVersion(ProgramOrderVersion.V2_VERSION.getValue());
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
            redisCache.expire(discardKey, 7, TimeUnit.DAYS);
            markProgramReconciliationDirty(programId);
            log.error("已写入 DISCARD_ORDER 等待对账重试回滚 programId : {} orderNumber : {}", programId, orderNumber);
        } catch (Exception writeException) {
            log.error("写入回滚失败留痕失败，需紧急人工处理 programId : {} orderNumber : {} seatIds : {}",
                    programId, orderNumber, seatVoList.stream().map(SeatVo::getId).toList(), writeException);
        }
    }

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

    public boolean seatsAllOwnedBy(Long orderNumber, Long programId, List<SeatVo> purchaseSeatVoList) {
        try {
            String expectedOwner = String.valueOf(orderNumber);
            for (SeatVo seatVo : purchaseSeatVoList) {
                String owner = redisCache.getForHash(
                        RedisKeyBuild.createRedisKey(
                                RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER, programId),
                        String.valueOf(seatVo.getId()), String.class);
                if (!Objects.equals(expectedOwner, owner)) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            log.warn("查询座位锁定归属失败，跳过即时回滚 orderNumber : {}", orderNumber, e);
            return false;
        }
    }

    public void writeDiscardOrder(OrderCreateMq orderCreateMq, Exception rollbackEx) {
        RedisKeyBuild discardKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.DISCARD_ORDER, orderCreateMq.getProgramId());
        DiscardOrder discardOrder = new DiscardOrder(orderCreateMq,
                DiscardOrderReason.ROLLBACK_FAIL.getCode(), String.valueOf(rollbackEx.getMessage()));
        redisCache.rightPushForList(discardKey, discardOrder);
        redisCache.expire(discardKey, 7, TimeUnit.DAYS);
        markProgramReconciliationDirty(orderCreateMq.getProgramId());
    }

    public void markProgramReconciliationDirty(Long programId) {
        if (programId == null) {
            return;
        }
        try {
            redisCache.putHash(RedisKeyBuild.createRedisKey(
                            RedisKeyManage.PROGRAM_RECONCILIATION_DIRTY),
                    String.valueOf(programId), "1", 7, TimeUnit.DAYS);
        } catch (Exception e) {
            log.warn("登记待对账节目失败 programId : {}", programId, e);
        }
    }

    public void rollbackProgramCache(Long programId, Long orderNumber, List<SeatVo> seatVoList,
                                     OrderStatus orderStatus) {
        if (!(Objects.equals(orderStatus.getCode(), OrderStatus.NO_PAY.getCode())
                || Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode()))) {
            throw new TicketFlowFrameException(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT);
        }
        List<String> keys = new ArrayList<>();
        keys.add(String.valueOf(orderStatus.getCode()));
        keys.add(RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER));
        keys.add(String.valueOf(programId));

        String[] data = new String[6];
        Map<Long, Long> ticketCategoryCountMap = seatVoList.stream()
                .collect(Collectors.groupingBy(SeatVo::getTicketCategoryId, Collectors.counting()));
        JSONArray jsonArray = new JSONArray();
        ticketCategoryCountMap.forEach((ticketCategoryId, count) -> {
            JSONObject jsonObject = new JSONObject();
            jsonObject.put("programTicketRemainNumberHashKey", RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION,
                    programId, ticketCategoryId).getRelKey());
            jsonObject.put("ticketCategoryId", String.valueOf(ticketCategoryId));
            if (Objects.equals(orderStatus.getCode(), OrderStatus.NO_PAY.getCode())) {
                jsonObject.put("count", "-" + count);
            } else {
                jsonObject.put("count", count);
            }
            jsonArray.add(jsonObject);
        });
        Map<Long, List<SeatVo>> seatVoMap = seatVoList.stream()
                .collect(Collectors.groupingBy(SeatVo::getTicketCategoryId));
        JSONArray delSeatIdJsonArray = new JSONArray();
        JSONArray addSeatDataJsonArray = new JSONArray();
        seatVoMap.forEach((ticketCategoryId, seats) -> {
            JSONObject delSeatIdJson = new JSONObject();
            JSONObject seatDataJson = new JSONObject();
            String seatHashKeyDel;
            String seatHashKeyAdd;
            if (Objects.equals(orderStatus.getCode(), OrderStatus.NO_PAY.getCode())) {
                seatHashKeyDel = RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH,
                        programId, ticketCategoryId).getRelKey();
                seatHashKeyAdd = RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH,
                        programId, ticketCategoryId).getRelKey();
                seats.forEach(seat -> seat.setSellStatus(SellStatus.LOCK.getCode()));
            } else {
                seatHashKeyDel = RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH,
                        programId, ticketCategoryId).getRelKey();
                seatHashKeyAdd = RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH,
                        programId, ticketCategoryId).getRelKey();
                seats.forEach(seat -> seat.setSellStatus(SellStatus.NO_SOLD.getCode()));
            }
            delSeatIdJson.put("seatHashKeyDel", seatHashKeyDel);
            delSeatIdJson.put("seatIdList", seats.stream().map(SeatVo::getId)
                    .map(String::valueOf).collect(Collectors.toList()));
            delSeatIdJsonArray.add(delSeatIdJson);
            seatDataJson.put("seatHashKeyAdd", seatHashKeyAdd);
            seatDataJson.put("lockHashKey", seatHashKeyDel);
            List<String> seatDataList = new ArrayList<>();
            for (SeatVo seat : seats) {
                seatDataList.add(String.valueOf(seat.getId()));
                // 回滚脚本会解析座位 JSON 统计票档；ID 必须保持字符串，
                // 否则超过 2^53 的 ticketCategoryId 会被 cjson 退化成 double。
                seatDataList.add(JSON.toJSONString(toLuaSeat(seat, programId)));
            }
            seatDataJson.put("seatDataList", seatDataList);
            addSeatDataJsonArray.add(seatDataJson);
        });

        data[0] = JSON.toJSONString(jsonArray);
        data[1] = JSON.toJSONString(delSeatIdJsonArray);
        data[2] = JSON.toJSONString(addSeatDataJsonArray);
        data[3] = String.valueOf(resolveProgramHashExpireSeconds(programId));
        data[4] = String.valueOf(orderNumber);
        data[5] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION);
        long migrated = programCacheRollbackOperate.programCacheOperate(keys, data);
        if (migrated < 0) {
            throw new TicketFlowFrameException(BaseCode.CACHE_NOT_READY.getCode(),
                    "座位回滚脚本未执行（脚本缺失或返回异常），保留待对账");
        }
        if (migrated == 0) {
            // 一个座位都没迁移：座位已不属于本单（owner 被覆盖/已释放），或缓存整段缺失。
            // 这不是错误，但必须留痕，避免"以为回滚了、其实什么都没做"。
            log.warn("座位回滚未迁移任何座位（owner 不匹配或缓存缺失）programId : {} orderNumber : {}",
                    programId, orderNumber);
            BusinessMetrics.increment(meterRegistry, Metrics.ROLLBACK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SKIPPED);
        } else {
            BusinessMetrics.increment(meterRegistry, Metrics.ROLLBACK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SUCCESS);
        }
    }

    private LuaSeat toLuaSeat(SeatVo seatVo, Long programId) {
        LuaSeat seat = new LuaSeat();
        seat.setId(String.valueOf(seatVo.getId()));
        seat.setProgramId(String.valueOf(seatVo.getProgramId() == null
                ? programId : seatVo.getProgramId()));
        seat.setTicketCategoryId(String.valueOf(seatVo.getTicketCategoryId()));
        seat.setTicketUserId(seatVo.getTicketUserId() == null
                ? null : String.valueOf(seatVo.getTicketUserId()));
        seat.setRowCode(seatVo.getRowCode());
        seat.setColCode(seatVo.getColCode());
        seat.setSeatType(seatVo.getSeatType());
        seat.setSeatTypeName(seatVo.getSeatTypeName());
        seat.setPrice(seatVo.getPrice());
        seat.setSellStatus(seatVo.getSellStatus());
        return seat;
    }

    private long resolveProgramHashExpireSeconds(Long programId) {
        try {
            ProgramShowTime programShowTime = programShowTimeService.getShowTime(programId);
            return Math.max(CacheTtlUtil.calculateExpireSeconds(programShowTime.getShowTime()),
                    PROGRAM_HASH_MIN_EXPIRE_SECONDS);
        } catch (Exception e) {
            log.warn("计算节目派生缓存有效期失败，回退最短安全值 programId : {}", programId, e);
            return PROGRAM_HASH_MIN_EXPIRE_SECONDS;
        }
    }
}