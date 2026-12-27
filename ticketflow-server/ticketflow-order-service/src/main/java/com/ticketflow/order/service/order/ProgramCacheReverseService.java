package com.ticketflow.order.service.order;

import com.ticketflow.order.service.waitlist.WaitlistService;

import com.ticketflow.order.cache.operate.ProgramCacheConvergeOperate;

import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.client.ProgramClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.constant.AccountOrderCountScript;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.contract.domain.LuaSeatUser;
import com.ticketflow.order.domain.SeatIdAndTicketUserIdDomain;
import com.ticketflow.contract.domain.WaitlistMatchResult;
import com.ticketflow.contract.dto.DarkPoolReleaseDto;
import com.ticketflow.contract.dto.DarkPoolRollbackDto;
import com.ticketflow.contract.dto.OrderTicketUserCreateDto;
import com.ticketflow.contract.dto.ProgramOperateDataDto;
import com.ticketflow.contract.dto.SeatSellStatusDto;
import com.ticketflow.contract.dto.TicketCategoryCountDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.RecordType;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.contract.vo.SeatSellStatusVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.ticketflow.constant.Constant.GLIDE_LINE;

/**
 * 订单侧的节目缓存逆向收敛：支付/取消/丢弃订单时，把位图座位状态与余票在 Redis 中收敛，
 * DB 侧统一由订单 outbox 收敛；V1/V2 只在座位状态语义上保留差异。
 * <p>
 * 这族逻辑只依赖 Redis、节目服务与订单表的只读查询，
 * 与订单状态机（CAS、事务、回调）无关；独立成类，避免
 * 「改退款」和「改座位回写」互相挤占同一个改动面。
 * <p>
 * 依赖方向单向：本类不持有 {@link OrderService}，由 {@link OrderService} 调用。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProgramCacheReverseService {

    /** 座位位图 owner/余票缓存的派生有效期：30 分钟。 */
    private static final long PROGRAM_HASH_EXPIRE_SECONDS = 1800L;

    /** 流水区在座位/余票基础上再保留 7 天，便于事后追溯。 */
    private static final long PROGRAM_RECORD_EXPIRE_SECONDS = 604800L;

    private static final RedisScript<Long> SAFE_DECR_ACCOUNT_ORDER_COUNT_SCRIPT =
            new DefaultRedisScript<>(AccountOrderCountScript.SAFE_DECREMENT, Long.class);

    private final OrderMapper orderMapper;
    private final ProgramClient programClient;
    private final RedisCache redisCache;
    private final ProgramCacheConvergeOperate programCacheConvergeOperate;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private WaitlistService waitlistService;

    /**
     * 安全回减用户维度的限购计数（Lua 原子执行，下限 0 且保留原 TTL）。
     */
    public void safeRollbackAccountOrderCount(Long userId, Long programId, int count) {
        try {
            RedisKeyBuild redisKeyBuild = RedisKeyBuild.createRedisKey(
                    RedisKeyManage.ACCOUNT_ORDER_COUNT, userId, programId);
            redisCache.executeScript(
                    SAFE_DECR_ACCOUNT_ORDER_COUNT_SCRIPT,
                    List.of(redisKeyBuild.getRelKey()),
                    String.valueOf(count));
        } catch (Exception e) {
            log.error("安全回退用户限购计数异常 userId: {}, programId: {}", userId, programId, e);
        }
    }

    /**
     * 调用 OrderProgramDataResolution.lua 收敛 Redis 位图座位与余票：
     * - 支付：owner 归属本单的座位 avail=0、sold=1 并清 owner，余票不变；
     * - 取消/退款：按实际迁移的座位数回补余票，恢复 avail_bm/sold_bm 并清 owner；
     * - 同时写入节目操作流水与座位-购票人映射。
     * V2 路径只负责 Lua 收敛 Redis；节目服务 DB 的收敛由订单事务里登记的 outbox 推动
     * （{@link ProgramSyncService}），推不动就退避重试，不能"推一次失败只看日志"。
     *
     * <p>
     * 方法只做 Redis 位图座位/余票收敛和排级索引失效，不需要 {@code orderVersion}：
     * DB 侧收敛统一交给 outbox（{@link ProgramSyncService}），
     * V1/V2 在 Redis 收敛上没有分支差异。
     * @throws TicketFlowFrameException 座位列表为空（{@code LOCK_SEAT_LIST_EMPTY}）
     */
    public void convergeProgramCache(Long programId, Long orderNumber, Map<Long, List<Long>> seatMap,
                                 OrderStatus orderStatus, Long identifierId, Long userId,
                                 List<SeatIdAndTicketUserIdDomain> seatIdAndTicketUserIdDomainList) {
        if (CollectionUtil.isEmpty(seatMap)) {
            throw new TicketFlowFrameException(BaseCode.LOCK_SEAT_LIST_EMPTY);
        }
        executeProgramCacheReverseLua(programId, orderNumber, seatMap, orderStatus, identifierId, userId,
                seatIdAndTicketUserIdDomainList);
        if (Objects.equals(orderStatus, OrderStatus.CANCEL) || Objects.equals(orderStatus, OrderStatus.REFUND)) {
            releaseToDarkPool(programId, seatMap);
        }
    }

    /**
     * 取消/退款释放的座位交给暗池撮合候补，命中后登记正式订单。
     * 失败只告警：不能因为暗池释放失败把已经提交的支付/取消流程标记成失败。
     */
    private void releaseToDarkPool(Long programId, Map<Long, List<Long>> seatMap) {
        for (Map.Entry<Long, List<Long>> entry : seatMap.entrySet()) {
            List<WaitlistMatchResult> matches = null;
            try {
                DarkPoolReleaseDto dto = new DarkPoolReleaseDto();
                dto.setProgramId(programId);
                dto.setTicketCategoryId(entry.getKey());
                dto.setSeatIds(entry.getValue());
                ApiResponse<List<WaitlistMatchResult>> response = programClient.releaseToDarkPool(dto);
                if (response == null || !Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode())
                        || CollectionUtil.isEmpty(response.getData())) {
                    continue;
                }
                matches = response.getData();
                if (waitlistService == null) {
                    rollbackDarkPoolMatches(programId, entry.getKey(), matches);
                    continue;
                }
                WaitlistService.FulfillOutcome outcome =
                        waitlistService.markFulfilled(matches, programId, entry.getKey());
                // 兑现订单补齐支付态 Redis 收敛（sold_bm=1、清 owner、写流水），DB 侧由 outbox 兜底
                for (WaitlistService.FulfilledOrder fulfilled : outcome.fulfilled()) {
                    try {
                        convergeProgramCache(programId, fulfilled.orderNumber(), fulfilled.seatMap(),
                                OrderStatus.PAY, fulfilled.identifierId(), fulfilled.userId(),
                                fulfilled.seatIdAndTicketUserIdList());
                    } catch (Exception e) {
                        log.error("候补兑现后 Redis 收敛失败，等待 outbox 兜底 orderNumber : {}",
                                fulfilled.orderNumber(), e);
                    }
                }
                // 候补已取消/过期/数据异常：暗池已把座位归属写成预生成订单号，必须回滚，否则座位永久锁死
                if (!outcome.unfulfilled().isEmpty()) {
                    rollbackDarkPoolMatches(programId, entry.getKey(), outcome.unfulfilled());
                }
            } catch (Exception e) {
                log.warn("释放座位进入暗池失败 programId : {} ticketCategoryId : {}", programId, entry.getKey(), e);
                if (matches != null) {
                    rollbackDarkPoolMatches(programId, entry.getKey(), matches);
                }
            }
        }
    }

    /** 回滚暗池撮合已占用的座位归属（仅 owner 仍为预生成订单号的座位会被释放） */
    private void rollbackDarkPoolMatches(Long programId, Long ticketCategoryId,
                                         List<WaitlistMatchResult> matches) {
        for (WaitlistMatchResult match : matches) {
            if (match == null || match.getOrderNumber() == null || CollectionUtil.isEmpty(match.getSeatIds())) {
                continue;
            }
            try {
                DarkPoolRollbackDto dto = new DarkPoolRollbackDto();
                dto.setProgramId(programId);
                dto.setTicketCategoryId(ticketCategoryId);
                dto.setOrderNumber(match.getOrderNumber());
                dto.setSeatIds(match.getSeatIds());
                programClient.rollbackDarkPoolMatch(dto);
            } catch (Exception e) {
                log.error("回滚暗池座位归属失败，需人工核对 programId : {} ticketCategoryId : {} orderNumber : {}",
                        programId, ticketCategoryId, match.getOrderNumber(), e);
            }
        }
    }



    /**
     * 丢弃订单（消息延迟超时被 CreateOrderConsumer 丢弃）的 Redis 座位回滚。
     * 订单从未入库，DB 座位/余票从未扣减，因此只回滚 Redis 缓存：
     * 座位恢复为未售状态，余票恢复，写入 INCREASE 流水。
     * 安全约束：
     * 1. 订单已存在（如消息重放）不执行回滚，避免释放已建订单的座位
     * 2. 座位 owner 不属于本单（已被别人买走或已释放）自动跳过，避免余票虚增
     */
    public void rollbackProgramSeatByDiscard(OrderCreateMq orderCreateMq) {
        tryRollbackProgramSeatByDiscard(orderCreateMq, true);
    }

    /**
     * 可裁决版本的丢弃回滚。
     *
     * @param allowDbRelease true=消费者已经明确放弃这条消息，可以连同节目 DB 一起恢复；
     *                       false=PENDING 仍在等待消费侧建单，只允许处理“DB 明确未锁座”的情况
     * @return true=已裁决（已释放或确认无需释放）；false=DB 可能仍在建单，必须保留 PENDING 下轮再试
     */
    public boolean tryRollbackProgramSeatByDiscard(OrderCreateMq orderCreateMq, boolean allowDbRelease) {
        // 订单已存在（消息重放等）不执行回滚，避免释放已建订单的座位
        Long orderCount = orderMapper.selectCount(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, orderCreateMq.getOrderNumber()));
        if (orderCount > 0) {
            log.info("丢弃订单回滚跳过 订单已存在 订单号 : {}", orderCreateMq.getOrderNumber());
            return true;
        }
        List<OrderTicketUserCreateDto> orderTicketUserCreateDtoList = orderCreateMq.getOrderTicketUserCreateDtoList();
        // 若 DB 已经被锁定过（例如网络抖动重试后被丢弃），必须反向恢复 DB 座位与库存
        RedisKeyBuild lockRecordKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_ORDER_LOCK_RECORD,
                orderCreateMq.getProgramId(),
                orderCreateMq.getOrderNumber());
        DbSeatState dbSeatState = queryDbSeatState(orderCreateMq, orderTicketUserCreateDtoList);
        boolean hasRedisLockSignal = Boolean.TRUE.equals(redisCache.hasKey(lockRecordKey));
        if (!allowDbRelease && (hasRedisLockSignal || dbSeatState != DbSeatState.NO_SOLD)) {
            // PENDING 还在等待消费侧建单：Redis 凭据存在、DB 座位仍是 LOCK、或者 DB 状态查不到，
            // 都不能先回滚 Redis，否则会出现“订单已建、座位没锁”。交给下一轮或 3 分钟强制裁决。
            log.info("PENDING 回滚延后：消费侧可能仍在建单 订单号 : {} redisSignal : {} dbSeatState : {}",
                    orderCreateMq.getOrderNumber(), hasRedisLockSignal, dbSeatState);
            return false;
        }
        if (allowDbRelease && dbSeatState == DbSeatState.UNKNOWN && !hasRedisLockSignal) {
            // 消费端已放弃，但节目服务查不到 DB 状态：不能凭猜测只回滚 Redis，
            // 否则 DB 会永久停在 LOCK。保留记录，下一轮对账再试。
            log.warn("丢弃订单 DB 座位状态无法确认，暂不回滚 订单号 : {}",
                    orderCreateMq.getOrderNumber());
            return false;
        }
        if (hasRedisLockSignal || dbSeatState == DbSeatState.LIVE) {
            boolean dbReleased = false;
            try {
                ProgramOperateDataDto operateDto = new ProgramOperateDataDto();
                operateDto.setProgramId(orderCreateMq.getProgramId());
                operateDto.setOrderNumber(orderCreateMq.getOrderNumber());
                operateDto.setOrderVersion(orderCreateMq.getOrderVersion());
                operateDto.setSellStatus(SellStatus.NO_SOLD.getCode());
                operateDto.setOperateStatus(OrderStatus.CANCEL.getCode());
                operateDto.setSeatIdList(orderTicketUserCreateDtoList.stream()
                        .map(OrderTicketUserCreateDto::getSeatId).collect(Collectors.toList()));
                Map<Long, Long> countMap = orderTicketUserCreateDtoList.stream()
                        .collect(Collectors.groupingBy(OrderTicketUserCreateDto::getTicketCategoryId, Collectors.counting()));
                List<TicketCategoryCountDto> ticketCategoryCountDtoList = countMap.entrySet().stream()
                        .map(entry -> new TicketCategoryCountDto(entry.getKey(), entry.getValue()))
                        .toList();
                operateDto.setTicketCategoryCountDtoList(ticketCategoryCountDtoList);
                ApiResponse<Boolean> programApiResponse = programClient.operateProgramData(operateDto);
                if (!Objects.equals(programApiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
                    log.error("丢弃订单回滚DB座位失败 订单号 : {} 响应 : {}", orderCreateMq.getOrderNumber(), JSON.toJSONString(programApiResponse));
                } else {
                    dbReleased = true;
                }
            } catch (Exception e) {
                log.error("丢弃订单回滚DB座位异常 订单号 : {}", orderCreateMq.getOrderNumber(), e);
            } finally {
                if (dbReleased) {
                    redisCache.del(lockRecordKey);
                }
            }
            if (!dbReleased) {
                log.warn("丢弃订单 DB 座位尚未释放，保留记录等待下一轮 orderNumber : {}",
                        orderCreateMq.getOrderNumber());
                return false;
            }
        }
        Map<Long, List<Long>> seatMap = orderTicketUserCreateDtoList.stream().collect(Collectors.groupingBy(
                OrderTicketUserCreateDto::getTicketCategoryId,
                Collectors.mapping(OrderTicketUserCreateDto::getSeatId, Collectors.toList())));
        // 座位是否可回滚由 Lua 的 owner 校验判定：owner 不是本单的跳过（已被别人买走或已释放，不能回滚成可售），
        // 重复调用只按实际释放的座位数回补余票，不会虚增。
        if (CollectionUtil.isEmpty(seatMap)) {
            log.info("丢弃订单回滚跳过 没有需要回滚的座位 订单号 : {}", orderCreateMq.getOrderNumber());
            return true;
        }
        List<SeatIdAndTicketUserIdDomain> seatIdAndTicketUserIdDomainList = new ArrayList<>();
        for (OrderTicketUserCreateDto orderTicketUserCreateDto : orderTicketUserCreateDtoList) {
            seatIdAndTicketUserIdDomainList.add(new SeatIdAndTicketUserIdDomain(orderTicketUserCreateDto.getSeatId(),
                    orderTicketUserCreateDto.getTicketUserId()));
        }
        executeProgramCacheReverseLua(
                orderCreateMq.getProgramId(),
                orderCreateMq.getOrderNumber(),
                seatMap,
                OrderStatus.CANCEL,
                orderCreateMq.getIdentifierId(),
                orderCreateMq.getUserId(),
                seatIdAndTicketUserIdDomainList);
        log.info("丢弃订单回滚Redis座位完成 订单号 : {}", orderCreateMq.getOrderNumber());
        return true;
    }

    /**
     * 查询节目 DB 的座位状态。UNKNOWN 表示“无法确认”，调用方必须按保守策略处理。
     */
    private DbSeatState queryDbSeatState(OrderCreateMq orderCreateMq,
                                         List<OrderTicketUserCreateDto> ticketUsers) {
        if (CollectionUtil.isEmpty(ticketUsers)) {
            return DbSeatState.UNKNOWN;
        }
        try {
            SeatSellStatusDto dto = new SeatSellStatusDto();
            dto.setProgramId(orderCreateMq.getProgramId());
            dto.setSeatIdList(ticketUsers.stream().map(OrderTicketUserCreateDto::getSeatId).toList());
            ApiResponse<List<SeatSellStatusVo>> response = programClient.selectSeatSellStatus(dto);
            if (response == null || !Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode())
                    || response.getData() == null
                    || response.getData().size() != dto.getSeatIdList().size()) {
                return DbSeatState.UNKNOWN;
            }
            boolean allNoSold = response.getData().stream()
                    .allMatch(seat -> Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode()));
            return allNoSold ? DbSeatState.NO_SOLD : DbSeatState.LIVE;
        } catch (Exception e) {
            log.warn("查询节目 DB 座位状态失败，按无法确认处理 订单号 : {}", orderCreateMq.getOrderNumber(), e);
            return DbSeatState.UNKNOWN;
        }
    }

    private enum DbSeatState {
        /** 全部座位已回到未售，可以安全回滚 Redis。 */
        NO_SOLD,
        /** 至少一个座位仍是锁定/已售，不能释放 Redis 座位。 */
        LIVE,
        /** 查询失败或返回不完整，必须按“可能仍被锁定”处理。 */
        UNKNOWN
    }

    /**
     * 统一构造并执行 OrderProgramDataResolution.lua（支付/取消与丢弃订单回滚共用）。
     */
    private void executeProgramCacheReverseLua(Long programId,
                                               Long orderNumber,
                                               Map<Long, List<Long>> seatMap,
                                               OrderStatus orderStatus,
                                               Long identifierId,
                                               Long userId,
                                               List<SeatIdAndTicketUserIdDomain> seatIdAndTicketUserIdDomainList) {
        JSONArray jsonArray = new JSONArray();
        JSONArray addSeatDatajsonArray = new JSONArray();
        boolean cancel = Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode());
        boolean refund = Objects.equals(orderStatus.getCode(), OrderStatus.REFUND.getCode());
        int targetSellStatus = Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode()) ? 3 : 1;
        seatMap.forEach((categoryId, seatIds) -> {
            List<String> seatIdKeys = seatIds.stream().filter(Objects::nonNull)
                    .map(String::valueOf).distinct().toList();
            Map<String, String> denseIdxMap = Map.of();
            try {
                denseIdxMap = redisCache.multiGetForHashWithNulls(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_DENSE_INDEX, programId, categoryId),
                        seatIdKeys, String.class);
            } catch (Exception e) {
                log.warn("读取座位密集下标映射失败 programId : {} categoryId : {}", programId, categoryId, e);
            }
            List<String> seatDataList = new ArrayList<>();
            int included = 0;
            for (String seatId : seatIdKeys) {
                String denseIdx = denseIdxMap.get(seatId);
                if (denseIdx == null) {
                    continue;
                }
                JSONObject seatJson = new JSONObject();
                seatJson.put("id", seatId);
                seatJson.put("ticketCategoryId", String.valueOf(categoryId));
                seatJson.put("denseIdx", Integer.valueOf(denseIdx));
                seatJson.put("sellStatus", targetSellStatus);
                seatDataList.add(seatId);
                seatDataList.add(seatJson.toJSONString());
                included++;
            }
            if (included == 0) {
                return;
            }
            JSONObject seatDatajsonObject = new JSONObject();
            seatDatajsonObject.put("seatDataList", seatDataList);
            addSeatDatajsonArray.add(seatDatajsonObject);
            JSONObject jsonObject = new JSONObject();
            jsonObject.put("programTicketRemainNumberHashKey", RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION, programId, categoryId).getRelKey());
            jsonObject.put("ticketCategoryId", String.valueOf(categoryId));
            jsonObject.put("count", included);
            jsonArray.add(jsonObject);
        });
        if (addSeatDatajsonArray.isEmpty()) {
            log.warn("座位位图密集下标缺失，跳过反向 Lua 执行 programId : {} orderNumber : {}",
                    programId, orderNumber);
            return;
        }
        List<String> keys = new ArrayList<>();
        keys.add(String.valueOf(orderStatus.getCode()));
        keys.add(String.valueOf(programId));
        keys.add(RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_RECORD));
        String recordType = cancel || refund ? RecordType.INCREASE.getValue() : RecordType.CHANGE_STATUS.getValue();
        keys.add(recordType + GLIDE_LINE + identifierId + GLIDE_LINE + userId);
        keys.add(recordType);
        keys.add("0");
        Object[] data = new String[11];
        data[0] = "[]";
        data[1] = JSON.toJSONString(addSeatDatajsonArray);
        data[2] = JSON.toJSONString(jsonArray);
        data[3] = JSON.toJSONString(seatIdAndTicketUserIdDomainList.stream()
                .map(item -> new LuaSeatUser(
                        String.valueOf(item.getSeatId()),
                        String.valueOf(item.getTicketUserId())))
                .toList());
        data[4] = String.valueOf(PROGRAM_HASH_EXPIRE_SECONDS);
        data[5] = String.valueOf(PROGRAM_RECORD_EXPIRE_SECONDS);
        data[6] = String.valueOf(orderNumber);
        data[7] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION);
        data[8] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP);
        data[9] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP);
        data[10] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER_CATEGORY);
        programCacheConvergeOperate.converge(keys, data);
    }



}
