package com.ticketflow.service;

import com.ticketflow.cache.OrderProgramCacheRollbackOperate;

import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.client.ProgramClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.constant.AccountOrderCountScript;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.domain.OrderCreateMq;
import com.ticketflow.domain.LuaSeat;
import com.ticketflow.domain.LuaSeatUser;
import com.ticketflow.service.domain.SeatIdAndTicketUserIdDomain;
import com.ticketflow.domain.WaitlistMatchResult;
import com.ticketflow.dto.DarkPoolReleaseDto;
import com.ticketflow.dto.OrderTicketUserCreateDto;
import com.ticketflow.dto.ProgramOperateDataDto;
import com.ticketflow.dto.SeatSellStatusDto;
import com.ticketflow.dto.TicketCategoryCountDto;
import com.ticketflow.entity.Order;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.RecordType;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.OrderMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.vo.SeatVo;
import com.ticketflow.vo.SeatSellStatusVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.ticketflow.constant.Constant.GLIDE_LINE;

/**
 * 订单侧的节目缓存逆向收敛：支付/取消/丢弃订单时，把座位与余票在 Redis 三区（LOCK / NO_SOLD / SOLD）之间迁移，
 * DB 侧统一由订单 outbox 收敛；V1/V2 只在历史座位状态语义上保留差异。
 * <p>
 * 从 {@link OrderService} 拆出：这族逻辑只依赖 Redis、节目服务与订单表的只读查询，
 * 与订单状态机（CAS、事务、回调）无关；混在一个 1500 行的类里时，
 * 「改退款」和「改座位回写」会互相挤占同一个改动面。
 * <p>
 * 依赖方向单向：本类不持有 {@link OrderService}，由 {@link OrderService} 调用。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderProgramCacheReverseService {

    /** 座位/余票三区 Hash 的派生有效期：30 分钟。 */
    private static final long PROGRAM_HASH_EXPIRE_SECONDS = 1800L;

    /** 流水区在座位/余票基础上再保留 7 天，便于事后追溯。 */
    private static final long PROGRAM_RECORD_EXPIRE_SECONDS = 604800L;

    private static final RedisScript<Long> SAFE_DECR_ACCOUNT_ORDER_COUNT_SCRIPT =
            new DefaultRedisScript<>(AccountOrderCountScript.SAFE_DECREMENT, Long.class);

    private final OrderMapper orderMapper;
    private final ProgramClient programClient;
    private final RedisCache redisCache;
    private final OrderProgramCacheRollbackOperate orderProgramCacheRollbackOperate;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private WaitlistOrderService waitlistOrderService;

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
     * 构造 4 个 JSON 参数传给 OrderProgramDataResolution.lua：
     * data[0] = unLockSeatIdjsonArray   —— 从 LOCK hash 删除的座位
     * data[1] = addSeatDatajsonArray     —— 写入 NO_SOLD / SOLD hash 的座位
     * data[2] = jsonArray                —— 调整余票数量（cancel 加回 / pay 扣减）
     * data[3] = seatIdAndTicketUserIdDomainList —— 购票人关联记录
     * V2 路径只负责 Lua 收敛 Redis；节目服务 DB 的收敛由订单事务里登记的 outbox 推动
     * （{@link OrderProgramSyncService}），推不动就退避重试，不再"推一次失败只看日志"。
     *
     * <p>
     * 不再接收 {@code orderVersion}：这个方法只做 Redis 三区迁移和排级索引失效，
     * DB 侧收敛统一交给 outbox（{@link OrderProgramSyncService}）。以前那个参数是
     * "V1 走一次性延迟消息"时代的残留，V1/V2 合并后它已经没有任何分支作用。
     */
    public void syncProgramCache(Long programId, Long orderNumber, Map<Long, List<Long>> seatMap,
                                 OrderStatus orderStatus, Long identifierId, Long userId,
                                 List<SeatIdAndTicketUserIdDomain> seatIdAndTicketUserIdDomainList) {
        if (CollectionUtil.isEmpty(seatMap)) {
            throw new TicketFlowFrameException(BaseCode.LOCK_SEAT_LIST_EMPTY);
        }
        Map<Long, List<SeatVo>> seatVoMap = new HashMap<>(seatMap.size());
        seatMap.forEach((k, v) -> {
            List<SeatVo> seatVoList = loadSeatVoForReverse(programId, k, v, orderStatus);
            if (CollectionUtil.isNotEmpty(seatVoList)) {
                seatVoMap.put(k, seatVoList);
            }
        });
        if (CollectionUtil.isEmpty(seatVoMap)) {
            // 所有座位都已被对立区占用（例如取消时发现这批座位已售出）：
            // 没有可迁移的座位，也没有可回补的余票。这里不能抛异常——调用点在 afterCommit 里，
            // 抛异常只会把一次「本来就该跳过」的情况记成同步失败。
            log.warn("取消/支付回写没有需要迁移的座位，座位均已被其它流程占用 programId : {} seatMap : {}", programId, seatMap);
            return;
        }
        executeProgramCacheReverseLua(programId, orderNumber, seatVoMap, orderStatus, identifierId, userId,
                seatIdAndTicketUserIdDomainList);
        // 座位状态已经变化：排级未售索引是派生态，必须失效。
        // 支付后索引里还留着已售座位 → 自动配座反复撞 40002；取消后回流座位不在索引里 → 明明有票却配不到。
        // 删除而不是原地更新：这里只有"变化的座位集合"，缺少完整未售集合，删掉后由下次配座从 no_sold hash 重建。
        invalidateRowSeatIndex(programId, seatVoMap.keySet().stream().toList());
        if (Objects.equals(orderStatus, OrderStatus.CANCEL) || Objects.equals(orderStatus, OrderStatus.REFUND)) {
            releaseToDarkPool(programId, seatMap);
        }
        // DB 侧收敛统一由订单事务里的 outbox（OrderProgramSyncService）推进：
        // V1 原先走"延迟消息一次性投递"，失败只留日志，DB 会永久停在旧状态；现在 V1/V2 共用同一套重试。
    }

    /**
     * 失效排级未售座位索引。失败只告警：索引本身有 TTL，最坏情况退化为短时自动配座不准，
     * 不能因为一次 Redis 删除失败把已经提交的支付/取消流程标记成失败。
     */
    private void releaseToDarkPool(Long programId, Map<Long, List<Long>> seatMap) {
        for (Map.Entry<Long, List<Long>> entry : seatMap.entrySet()) {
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
                if (waitlistOrderService != null) {
                    waitlistOrderService.markFulfilled(response.getData(), programId, entry.getKey());
                }
            } catch (Exception e) {
                log.warn("释放座位进入暗池失败 programId : {} ticketCategoryId : {}", programId, entry.getKey(), e);
            }
        }
    }

    private void invalidateRowSeatIndex(Long programId, List<Long> ticketCategoryIdList) {
        for (Long ticketCategoryId : ticketCategoryIdList) {
            try {
                redisCache.del(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_ROW_INDEX, programId, ticketCategoryId));
            } catch (Exception e) {
                log.error("失效排级座位索引失败 programId : {} ticketCategoryId : {}",
                        programId, ticketCategoryId, e);
            }
        }
    }

    /**
     * 丢弃订单（消息延迟超时被 CreateOrderConsumer 丢弃）的 Redis 座位回滚。
     * 订单从未入库，DB 座位/余票从未扣减，因此只回滚 Redis 缓存：
     * 座位 LOCK → NO_SOLD，余票恢复，写入 INCREASE 流水。
     * 安全约束：
     * 1. 订单已存在（如消息重放）不执行回滚，避免释放已建订单的座位
     * 2. 座位已不在锁定集合（如缓存重建后复活）自动跳过，避免余票虚增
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
        // 座位是否可回滚由 loadSeatVoForReverse 判定：在 SOLD 区的跳过（已被别人买走，不能回滚成可售），
        // 其余座位即使已不在 LOCK 区也要回写——重复回写的余票虚增由 Lua 的 HEXISTS 幂等判据挡住。
        Map<Long, List<SeatVo>> seatVoMap = new HashMap<>(seatMap.size());
        seatMap.forEach((k, v) -> {
            List<SeatVo> seatVoList = loadSeatVoForReverse(
                    orderCreateMq.getProgramId(), k, v, OrderStatus.CANCEL);
            if (CollectionUtil.isNotEmpty(seatVoList)) {
                seatVoMap.put(k, seatVoList);
            }
        });
        if (CollectionUtil.isEmpty(seatVoMap)) {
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
                seatVoMap,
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
                                               Map<Long, List<SeatVo>> seatVoMap,
                                               OrderStatus orderStatus,
                                               Long identifierId,
                                               Long userId,
                                               List<SeatIdAndTicketUserIdDomain> seatIdAndTicketUserIdDomainList) {
        JSONArray jsonArray = new JSONArray();
        JSONArray addSeatDatajsonArray = new JSONArray();
        JSONArray unLockSeatIdjsonArray = new JSONArray();
        boolean cancel = Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode());
        boolean refund = Objects.equals(orderStatus.getCode(), OrderStatus.REFUND.getCode());
        seatVoMap.forEach((k, v) -> {
            JSONObject unLockSeatIdjsonObject = new JSONObject();
            unLockSeatIdjsonObject.put("programSeatLockHashKey", RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, k).getRelKey());
            unLockSeatIdjsonObject.put("unLockSeatIdList", v.stream()
                    .map(SeatVo::getId).map(String::valueOf).collect(Collectors.toList()));
            unLockSeatIdjsonArray.add(unLockSeatIdjsonObject);
            JSONObject seatDatajsonObject = new JSONObject();
            String seatHashKeyAdd = "";
            if (cancel || refund) {
                seatHashKeyAdd = RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, programId, k).getRelKey();
                for (SeatVo seatVo : v) {
                    seatVo.setSellStatus(SellStatus.NO_SOLD.getCode());
                }
            } else if (Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode())) {
                seatHashKeyAdd = RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH, programId, k).getRelKey();
                for (SeatVo seatVo : v) {
                    seatVo.setSellStatus(SellStatus.SOLD.getCode());
                }
            }
            seatDatajsonObject.put("seatHashKeyAdd", seatHashKeyAdd);
            // lockHashKey 在 Lua 里代表“源区”：取消/支付是 LOCK，退款是 SOLD。
            // 保留字段名是为了兼容既有脚本参数；语义由 operate_status 决定。
            seatDatajsonObject.put("lockHashKey", RedisKeyBuild.createRedisKey(
                    refund ? RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH
                            : RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, k).getRelKey());
            List<String> seatDataList = new ArrayList<>();
            List<String> seatIdKeys = v.stream().map(SeatVo::getId).filter(Objects::nonNull)
                    .map(String::valueOf).toList();
            Map<String, String> denseIdxMap = Map.of();
            try {
                denseIdxMap = redisCache.multiGetForHashWithNulls(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_DENSE_INDEX, programId, k), seatIdKeys, String.class);
            } catch (Exception e) {
                log.warn("读取座位密集下标映射失败 programId : {} categoryId : {}", programId, k, e);
            }
            for (SeatVo seatVo : v) {
                seatDataList.add(String.valueOf(seatVo.getId()));
                LuaSeat luaSeat = toLuaSeat(seatVo);
                String denseIdx = denseIdxMap.get(String.valueOf(seatVo.getId()));
                if (denseIdx != null) {
                    try {
                        luaSeat.setDenseIdx(Integer.valueOf(denseIdx));
                    } catch (NumberFormatException ignored) {
                        luaSeat.setDenseIdx(null);
                    }
                }
                seatDataList.add(JSON.toJSONString(luaSeat));
            }
            seatDatajsonObject.put("seatDataList", seatDataList);
            addSeatDatajsonArray.add(seatDatajsonObject);
            JSONObject jsonObject = new JSONObject();
            jsonObject.put("programTicketRemainNumberHashKey", RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION, programId, k).getRelKey());
            jsonObject.put("ticketCategoryId", String.valueOf(k));
            jsonObject.put("count", v.size());
            jsonArray.add(jsonObject);
        });
        List<String> keys = new ArrayList<>();
        keys.add(String.valueOf(orderStatus.getCode()));
        keys.add(String.valueOf(programId));
        keys.add(RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_RECORD));
        String recordType = cancel || refund ? RecordType.INCREASE.getValue() : RecordType.CHANGE_STATUS.getValue();
        keys.add(recordType + GLIDE_LINE + identifierId + GLIDE_LINE + userId);
        keys.add(recordType);
        keys.add(RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER));
        Object[] data = new String[11];
        data[0] = JSON.toJSONString(unLockSeatIdjsonArray);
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
        // 座位图版本号 key 模板：支付/取消/退款迁移座位后自增，选座页据此判断是否需要重拉。
        data[7] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION);
        data[8] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP);
        data[9] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP);
        data[10] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER_CATEGORY);
        orderProgramCacheRollbackOperate.programCacheReverseOperate(keys, data);
    }

    private LuaSeat toLuaSeat(SeatVo seatVo) {
        LuaSeat seat = new LuaSeat();
        seat.setId(String.valueOf(seatVo.getId()));
        seat.setProgramId(String.valueOf(seatVo.getProgramId()));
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

    /**
     * 取消/支付回写时构造要去迁移的座位数据。
     * <p>
     * 这里以前直接用 {@code multiGetForHash(PROGRAM_SEAT_LOCK_RESOLUTION_HASH, seatIds)}，有两个坑：
     * 一是 {@code multiGetForHash} 在首个 field 缺失时整批返空、中间缺失时用 {@code filter(Objects::nonNull)}
     * 静默截断，调用方根本不知道少了哪几个座位；
     * 二是「创建订单成功后座位已从 LOCK 区挪到 SOLD 区」和「缓存重建整片覆盖 LOCK 区」都是常态，
     * 于是取消时 LOCK 区查不到这批座位经常发生——据此整票档跳过是不行的，
     * 座位会一直停在锁定状态、余票也不回补（压测里表现为关单后成千上万个锁座不收敛）。
     * <p>
     * 现在的取数顺序：LOCK 区（最权威）→ 目标区（座位被前一次操作挪走时补全字段）
     * → 都没有就用订单自带的 {@code seatId + ticketCategoryId} 构造最小 SeatVo。
     * 若座位出现在「目标区之外的另一区」，说明它已经被别的流程处理过（例如取消时发现它已售出），
     * 这时直接跳过该座位，不覆盖它的状态——宁可少回滚一个，也不能把别人卖掉的座位重新变成可售。
     * 最小 SeatVo 缺 rowCode/colCode/price，只用于 Redis 三区迁移与余票回补，不参与展示；
     * DB 侧由 outbox 的 {@code operateProgramData} 按座位 id 收敛，同样不读这些字段。
     */
    private List<SeatVo> loadSeatVoForReverse(Long programId, Long ticketCategoryId, List<Long> seatIdList, OrderStatus orderStatus) {
        List<SeatVo> seatVoList = new ArrayList<>(seatIdList.size());
        boolean cancel = Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode());
        boolean refund = Objects.equals(orderStatus.getCode(), OrderStatus.REFUND.getCode());
        RedisKeyBuild lockKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, ticketCategoryId);
        RedisKeyBuild soldKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH, programId, ticketCategoryId);
        RedisKeyBuild targetKey = cancel || refund
                ? RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, programId, ticketCategoryId)
                : soldKey;
        // 退款从“已售区”回迁；未支付取消从“锁定区”回迁；支付则从“锁定区”迁到“已售区”。
        RedisKeyBuild sourceKey = refund ? soldKey : lockKey;
        RedisKeyBuild oppositeKey = refund
                ? lockKey
                : (cancel ? soldKey
                : RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, programId, ticketCategoryId));
        List<String> hashKeys = seatIdList.stream()
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .distinct()
                .toList();
        Map<String, SeatVo> sourceSeats = Map.of();
        Map<String, SeatVo> targetSeats = Map.of();
        Map<String, SeatVo> oppositeSeats = Map.of();
        try {
            sourceSeats = redisCache.multiGetForHashWithNulls(sourceKey, hashKeys, SeatVo.class);
            targetSeats = redisCache.multiGetForHashWithNulls(targetKey, hashKeys, SeatVo.class);
            oppositeSeats = redisCache.multiGetForHashWithNulls(oppositeKey, hashKeys, SeatVo.class);
        } catch (Exception e) {
            // 批量读失败按“全部查不到”处理，下面使用订单座位兜底，不让整条链路因缓存读失败而中断
            log.warn("批量读取座位缓存失败，改用订单座位兜底 programId : {} ticketCategoryId : {}",
                    programId, ticketCategoryId, e);
        }
        int fallbackCount = 0;
        int skippedCount = 0;
        for (Long seatId : seatIdList) {
            if (Objects.isNull(seatId)) {
                continue;
            }
            String hashKey = String.valueOf(seatId);
            SeatVo seatVo = sourceSeats.get(hashKey);
            if (Objects.isNull(seatVo)) {
                seatVo = targetSeats.get(hashKey);
            }
            if (Objects.isNull(seatVo) && Objects.nonNull(oppositeSeats.get(hashKey))) {
                // 座位已被对立区占用：本次操作不能覆盖它
                skippedCount++;
                continue;
            }
            if (Objects.isNull(seatVo)) {
                seatVo = new SeatVo();
                seatVo.setId(seatId);
                seatVo.setProgramId(programId);
                seatVo.setTicketCategoryId(ticketCategoryId);
                fallbackCount++;
            }
            seatVoList.add(seatVo);
        }
        if (fallbackCount > 0 || skippedCount > 0) {
            log.info("取消/支付回写座位缓存命中不全 programId : {} ticketCategoryId : {} total : {} fallback : {} skipped : {}",
                    programId, ticketCategoryId, seatIdList.size(), fallbackCount, skippedCount);
        }
        return seatVoList;
    }
}