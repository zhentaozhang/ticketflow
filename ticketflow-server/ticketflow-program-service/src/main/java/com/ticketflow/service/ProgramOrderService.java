package com.ticketflow.service;

import com.ticketflow.service.domain.CreateOrderTemporaryData;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.toolkit.UidGenerator;
import com.ticketflow.base.ThreadPoolFactory;
import com.ticketflow.client.OrderClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.constant.AccountOrderCountScript;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.domain.DiscardOrder;
import com.ticketflow.domain.OrderCreateMq;
import com.ticketflow.domain.PendingOrder;
import com.ticketflow.domain.PurchaseSeat;
import com.ticketflow.dto.DelayOrderCancelDto;
import com.ticketflow.dto.OrderCreateDto;
import com.ticketflow.dto.OrderTicketUserCreateDto;
import com.ticketflow.dto.ProgramOrderCreateDto;
import com.ticketflow.dto.SeatDto;
import com.ticketflow.entity.ProgramRecordTask;
import com.ticketflow.entity.ProgramShowTime;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.DiscardOrderReason;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.RecordType;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import io.micrometer.core.instrument.MeterRegistry;
import com.ticketflow.mapper.ProgramRecordTaskMapper;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.util.CacheTtlUtil;
import com.ticketflow.messaging.DelayOrderCancelSend;
import com.ticketflow.messaging.CreateOrderSend;
import com.ticketflow.cache.ProgramCacheCreateOrderData;
import com.ticketflow.cache.ProgramCacheCreateOrderOperate;
import com.ticketflow.cache.ProgramCacheRollbackOperate;
import com.ticketflow.util.DateUtils;
import com.ticketflow.vo.ProgramVo;
import com.ticketflow.vo.SeatVo;
import com.ticketflow.vo.TicketCategoryVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.ticketflow.constant.Constant.GLIDE_LINE;

/**
 * 订单创建核心 Facade。
 * 聚合订单创建全流程：参数校验 → 防重复检查 → 余票锁定(Lua) → 座位锁定(Lua) →
 * 订单持久化(DB) → 支付回调 → 座位最终状态更新(Lua)
 * <p>
 * 对外暴露 2 条路径：
 * create()                 — V1 同步路径（委托 createNew）
 * createNewAsyncAfterLock() — V2 Kafka 异步路径的锁外发送段
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProgramOrderService {

    /**
     * 不选座自动匹配：候选座位被并发订单抢占时的最大重试次数（默认值）。
     * 多实例下本地锁只保证单机串行，跨实例抢占只能靠 Lua 40001-3 裁决 + 重试消化，
     * 重试次数过低会把"系统内部抢座失败"误暴露给用户，故取 3 次。
     * <p>
     * 本地票档锁只覆盖单实例，多实例部署时跨实例抢占仍然只能靠这条重试消化，
     * 因此做成可配置：并发抬高后可上调（{@code ticketflow.order.auto-match-retry-times}）。
     */
    private static final int DEFAULT_AUTO_MATCH_RETRY_TIMES = 3;

    @Value("${ticketflow.order.auto-match-retry-times:" + DEFAULT_AUTO_MATCH_RETRY_TIMES + "}")
    private int autoMatchRetryTimes = DEFAULT_AUTO_MATCH_RETRY_TIMES;

    /**
     * Kafka 发送建单消息的最大等待时间（毫秒）。
     * 超时降级为"已受理 + PENDING 待确认"（订单终态由对账裁决），
     * 因此无需长时间阻塞请求线程；500ms 已覆盖正常发送，超时路径不影响正确性。
     */
    private static final long KAFKA_SEND_AWAIT_MS = 500L;

    /**
     * 单账号限购计数原子回退脚本（与 order-service 共用同一份语义）。
     */
    private static final RedisScript<Long> SAFE_DECR_ACCOUNT_ORDER_COUNT_SCRIPT =
            new DefaultRedisScript<>(AccountOrderCountScript.SAFE_DECREMENT, Long.class);

    /**
     * 座位/余票派生 hash 的最短有效期（秒）。
     * 演出时间算出来的值可能很短（临近开演）甚至已经过期，但未支付订单的自动取消窗口
     * 需要这些 key 还在——锁定座位一旦提前过期，取消时 HINCRBY 会在空 key 上从 0 起算。
     * 30 分钟远大于取消窗口，同时也能让陈旧派生数据自愈过期。
     */
    private static final long PROGRAM_HASH_MIN_EXPIRE_SECONDS = 1800L;

    /**
     * 节目操作流水 hash 的保留时长（秒），在座位/余票有效期之上额外保留 7 天。
     * 流水只增不减会永久驻留，但对账需要用近期流水，所以"过期"而非"永存"。
     */
    private static final long PROGRAM_RECORD_RETAIN_SECONDS = 604800L;

    /**
     * 缓存就绪探测一次要查的 key 数量：座位三区（未售/锁定/已售）+ 票档余票。
     * 单独提出来是为了在取结果时做长度校验——pipeline 结果缺失时按未就绪处理，
     * 而不是让 {@code existsList.get(3)} 直接抛越界。
     */
    private static final int READY_KEY_COUNT = 4;

    /**
     * 对账记录任务专用线程池：与通用 BusinessThreadPool 隔离。
     * 下单每笔都会投递一个对账记录任务，高频且必须落库（否则对账缺失），
     * 混用通用池会在尖峰期被其打满并抛异常，进而在下单线程同步插库、拖垮秒杀 RT。
     * 独立池 + 有界队列 + CallerRunsPolicy（饱和时由提交线程亲自执行，形成背压，绝不丢任务）。
     */
    private static final ThreadPoolExecutor PROGRAM_RECORD_TASK_EXECUTOR = ThreadPoolFactory.bulkhead(
            "program-record-task",
            4, 16, 10000,
            new ThreadPoolExecutor.CallerRunsPolicy());

    private final OrderClient orderClient;
    private final UidGenerator uidGenerator;
    private final MeterRegistry meterRegistry;
    private final ProgramCacheRollbackOperate programCacheRollbackOperate;
    private final ProgramCacheCreateOrderOperate programCacheCreateOrderOperate;
    private final DelayOrderCancelSend delayOrderCancelSend;
    private final CreateOrderSend createOrderSend;
    private final ProgramService programService;
    private final ProgramShowTimeService programShowTimeService;
    private final TicketCategoryService ticketCategoryService;
    private final SeatService seatService;
    private final ProgramRecordTaskMapper programRecordTaskMapper;
    private final com.ticketflow.redis.RedisCache redisCache;
    /**
     * 在轻量排级座位映射中寻找单排内连续相邻的 seatCount 个座位。
     * 避免大 Hash 全量拉取与排序，内存中耗时 < 0.1ms。
     * <p>
     * 每个排内的列表必须已按列号升序（由 {@code SeatService} 构建行索引时保证）；
     * 并发抢占时调用方只剔除被抢座位，不重新排序。
     *
     * @param rowSeatMap 排号 -> 该排未售座位（按列号升序）
     * @param seatCount  需要匹配的座位数量
     * @return 匹配到的相邻座位；不足时返回空列表
     */
    List<SeatVo> matchAdjacentSeatsInRowMap(Map<String, List<SeatVo>> rowSeatMap, int seatCount) {
        if (CollectionUtil.isEmpty(rowSeatMap)) {
            return new ArrayList<>();
        }
        for (Map.Entry<String, List<SeatVo>> entry : rowSeatMap.entrySet()) {
            List<SeatVo> rowList = entry.getValue();
            if (CollectionUtil.isEmpty(rowList) || rowList.size() < seatCount) {
                continue;
            }
            // 排内滑动窗口寻找连续座位
            for (int i = 0; i <= rowList.size() - seatCount; i++) {
                boolean adjacent = true;
                for (int j = 0; j < seatCount - 1; j++) {
                    SeatVo current = rowList.get(i + j);
                    SeatVo next = rowList.get(i + j + 1);
                    if (next.getColCode() - current.getColCode() != 1) {
                        adjacent = false;
                        break;
                    }
                }
                if (adjacent) {
                    return new ArrayList<>(rowList.subList(i, i + seatCount));
                }
            }
        }
        return new ArrayList<>();
    }

    /**
     * 获取购票时票档列表。
     * 传入选座列表则逐座校验票档存在性，否则按 ticketCategoryId 校验。
     *
     * @param programOrderCreateDto 订单创建参数
     * @param showTime              演出时间
     * @return 有效的票档 Vo 列表
     */
    public List<TicketCategoryVo> getTicketCategoryList(ProgramOrderCreateDto programOrderCreateDto, Date showTime) {
        List<TicketCategoryVo> getTicketCategoryVoList = new ArrayList<>();
        List<TicketCategoryVo> ticketCategoryVoList =
                ticketCategoryService.listTicketCategoryByProgramId(programOrderCreateDto.getProgramId(),
                        showTime);
        Map<Long, TicketCategoryVo> ticketCategoryVoMap =
                ticketCategoryVoList.stream()
                        .collect(Collectors.toMap(TicketCategoryVo::getId, ticketCategoryVo -> ticketCategoryVo));
        List<SeatDto> seatDtoList = programOrderCreateDto.getSeatDtoList();
        if (CollectionUtil.isNotEmpty(seatDtoList)) {
            for (SeatDto seatDto : seatDtoList) {
                TicketCategoryVo ticketCategoryVo = ticketCategoryVoMap.get(seatDto.getTicketCategoryId());
                if (Objects.nonNull(ticketCategoryVo)) {
                    getTicketCategoryVoList.add(ticketCategoryVo);
                } else {
                    throw new TicketFlowFrameException(BaseCode.TICKET_CATEGORY_NOT_EXIST_V2);
                }
            }
        } else {
            TicketCategoryVo ticketCategoryVo = ticketCategoryVoMap.get(programOrderCreateDto.getTicketCategoryId());
            if (Objects.nonNull(ticketCategoryVo)) {
                getTicketCategoryVoList.add(ticketCategoryVo);
            } else {
                throw new TicketFlowFrameException(BaseCode.TICKET_CATEGORY_NOT_EXIST_V2);
            }
        }
        return getTicketCategoryVoList;
    }

    /**
     * 同步创建路径。
     * Lua 原子扣减 Redis 余票与锁定座位，然后 RPC 调 order-service 创建订单。
     *
     * @param programOrderCreateDto 订单创建参数
     * @param orderVersion          订单版本号
     * @return 订单编号
     */
    public String createNew(ProgramOrderCreateDto programOrderCreateDto, Integer orderVersion) {
        CreateOrderTemporaryData createOrderTemporaryData = prepareProgramCacheForCreate(programOrderCreateDto);
        List<SeatVo> purchaseSeatList = createOrderTemporaryData.getPurchaseSeatList().stream()
                .map(this::convertToSeatVo)
                .collect(Collectors.toList());
        return doCreate(programOrderCreateDto, purchaseSeatList, orderVersion,
                createOrderTemporaryData.getIdentifierId());
    }

    private SeatVo convertToSeatVo(PurchaseSeat purchaseSeat) {
        if (purchaseSeat == null) {
            return null;
        }
        SeatVo seatVo = new SeatVo();
        seatVo.setId(purchaseSeat.getId());
        seatVo.setProgramId(purchaseSeat.getProgramId());
        seatVo.setTicketCategoryId(purchaseSeat.getTicketCategoryId());
        seatVo.setRowCode(purchaseSeat.getRowCode());
        seatVo.setColCode(purchaseSeat.getColCode());
        seatVo.setSeatType(purchaseSeat.getSeatType());
        seatVo.setSeatTypeName(purchaseSeat.getSeatTypeName());
        seatVo.setPrice(purchaseSeat.getPrice());
        seatVo.setSellStatus(purchaseSeat.getSellStatus());
        seatVo.setTicketUserId(purchaseSeat.getTicketUserId());
        return seatVo;
    }

    /**
     * 确保下单用到的缓存已就绪（座位缓存 + 余票缓存）。
     * <p>
     * <b>必须在进入票档本地锁之前调用。</b>座位缓存是一个票档两万个 field 的全量 Hash，
     * 冷缓存时加载一次要读整张座位表再写进 Redis，是百毫秒级甚至秒级的重活；
     * 而冷缓存正好发生在开票那一下——把它放在锁内做，第一批请求会把本地锁占满，
     * 后面所有请求在 tryLock(3 秒) 上排队失败（70005）。
     * <p>
     * 这两个加载方法内部各自有防并发：
     * {@code seatService.listSeat} 带 {@code @ServiceLock(Read)} +
     * ReentrantLock(GET_SEAT_LOCK) 双重检查，
     * {@code getRedisRemainNumber} 也带读锁，
     * 所以锁外并发调用是安全的：同一个票档只会有一个请求真的去读库，其余直接命中缓存或走双重检查的快路径。
     *
     * @param programOrderCreateDto 订单创建参数
     */
    public void ensureProgramCacheReady(ProgramOrderCreateDto programOrderCreateDto) {
        ProgramShowTime programShowTime =
                programShowTimeService.getShowTime(programOrderCreateDto.getProgramId());
        for (TicketCategoryVo ticketCategory : getTicketCategoryList(programOrderCreateDto, programShowTime.getShowTime())) {
            ensureTicketCategoryCache(programOrderCreateDto.getProgramId(), ticketCategory.getId(),
                    programShowTime.getShowTime());
        }
    }

    /**
     * 单个票档的缓存就绪检查：缺失才加载，已就绪则只花几次 hasKey 的代价。
     * <p>
     * 锁外（{@link #ensureProgramCacheReady}）和锁内（{@link #prepareProgramCacheForCreate}）都会调它：
     * 锁外是先手，保证正常路径不会在临界区里做重活；锁内那次是兜底，
     * 防止"预热之后、进锁之前"这一小段里缓存又失效（正常路径下这里只会命中缓存，不走加载）。
     */
    private void ensureTicketCategoryCache(Long programId, Long ticketCategoryId, Date showTime) {
        //一次 pipeline 拿齐座位三区 + 余票共 4 个 key 的存在性，替代最多 4 次串行 hasKey（每单省 1~3 次 Redis 往返）
        List<Boolean> existsList = redisCache.hasKeys(List.of(
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, programId, ticketCategoryId),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, ticketCategoryId),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH, programId, ticketCategoryId),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION, programId, ticketCategoryId)));
        if (existsList.size() < READY_KEY_COUNT) {
            // 探测结果不完整时按「全部未就绪」处理：宁可多做一次幂等预热，也不要把缺失的缓存当成已就绪
            // 放过去——那会让下单 Lua 直接撞 40039（座位/余票整段缺失），把预热成本推给临界区。
            log.warn("缓存就绪探测返回条数不足，按未就绪处理 programId : {} ticketCategoryId : {} size : {}",
                    programId, ticketCategoryId, existsList.size());
            existsList = List.of(false, false, false, false);
        }
        //座位三区任一存在即视为已预热，跳过全量拉取：该 hash 每档 2 万 field，全量读+JSON 反序列化开销大。
        //必须三区联合判断：仅查 no_sold 会在 no_sold 扣空（hash 自动删除）但 lock 仍有座位时误判未预热，
        //触发 DB 回写导致已锁座位复活（超卖）。
        boolean seatCached = Boolean.TRUE.equals(existsList.get(0))
                || Boolean.TRUE.equals(existsList.get(1))
                || Boolean.TRUE.equals(existsList.get(2));
        if (!seatCached) {
            seatService.listSeat(programId, ticketCategoryId,
                    CacheTtlUtil.calculateExpireSeconds(showTime), TimeUnit.SECONDS);
        }
        //余票缓存已预热时跳过：getRedisRemainNumber 带 @ServiceLock(Read) 分布式读锁，
        //每次调用会获取 Redisson 读锁；返回值此处未使用，仅需确保缓存存在。
        if (!Boolean.TRUE.equals(existsList.get(3))) {
            ticketCategoryService.getRedisRemainNumber(programId, ticketCategoryId);
        }
    }

    /**
     * 执行 Lua 脚本完成 Redis 缓存原子操作。
     * 构造 Lua 参数 → 原子扣减余票 + 锁定座位 + 写入操作记录。
     * <p>
     * 缓存就绪由调用方负责（{@link #ensureProgramCacheReady}）——正常路径下这里拿到缓存直接扣减；
     * 这里仍保留一次兜底检查，但它是防御性的，不应该成为常规路径。
     * <p>
     * 真的撞上缓存整段缺失（40039）时，会重建一次缓存并重试一次，
     * 见 {@link #operateProgramCacheWithRebuild}。
     *
     * @param programOrderCreateDto 订单创建参数
     * @return 包含操作标识与已锁定座位列表的临时数据
     */
    public CreateOrderTemporaryData prepareProgramCacheForCreate(ProgramOrderCreateDto programOrderCreateDto) {
        return prepareProgramCacheForCreate(programOrderCreateDto, false);
    }

    /**
     * 扣减前的缓存准备。
     *
     * @param cacheReadyVerified 调用方是否刚做过 {@link #ensureProgramCacheReady} 且中间没有跨过任何等待点。
     *                           为 true 时跳过重复的 4-key 探测，省一次 Redis pipeline 往返。
     *                           V2 在预热之后立即进入扣减，可以传 true；V1 直接调用本方法，传 false。
     */
    public CreateOrderTemporaryData prepareProgramCacheForCreate(ProgramOrderCreateDto programOrderCreateDto,
                                                                 boolean cacheReadyVerified) {
        //从多级缓存中查找节目演出时间ProgramShowTime
        ProgramShowTime programShowTime =
                programShowTimeService.getShowTime(programOrderCreateDto.getProgramId());
        //查询对应的票档类型
        List<TicketCategoryVo> getTicketCategoryList =
                getTicketCategoryList(programOrderCreateDto, programShowTime.getShowTime());
        //兜底：调用方没做过预热时才探测。即便这里漏判，Lua 的 40039 也会由 operateProgramCacheWithRebuild 重建重试。
        if (!cacheReadyVerified) {
            for (TicketCategoryVo ticketCategory : getTicketCategoryList) {
                ensureTicketCategoryCache(programOrderCreateDto.getProgramId(), ticketCategory.getId(),
                        programShowTime.getShowTime());
            }
        }
        Long programId = programOrderCreateDto.getProgramId();
        List<SeatDto> seatDtoList = programOrderCreateDto.getSeatDtoList();
        List<Long> ticketUserIdList = programOrderCreateDto.getTicketUserIdList();
        if (CollectionUtil.isNotEmpty(seatDtoList)) {
            // 座位去重与购票人数量校验前置到 Lua 之前：重复座位会被当成多张票扣库存，
            // 购票人少一个则下面的 setTicketUserId 直接越界。
            long distinctSeatCount = seatDtoList.stream().map(SeatDto::getId).distinct().count();
            if (distinctSeatCount != seatDtoList.size()) {
                throw new TicketFlowFrameException(BaseCode.SEAT_DUPLICATE);
            }
            if (CollectionUtil.isEmpty(ticketUserIdList) || ticketUserIdList.size() != seatDtoList.size()) {
                throw new TicketFlowFrameException(BaseCode.TICKET_USER_EMPTY);
            }
        }
        int currentPurchaseCount = CollectionUtil.isNotEmpty(seatDtoList) ? seatDtoList.size() : programOrderCreateDto.getTicketCount();

        // 限购配置必须 fail-closed：旧实现把"节目缓存缺失"当成 perAccountLimit=0（不限购），
        // 一次缓存抖动就能让黄牛在限购节目上无限下单。这里先回源，仍拿不到就明确失败，
        // 绝不允许把"未知"降级成"不限购"。
        ProgramVo programVo = programService.getLocalOnly(programId);
        if (programVo == null) {
            programVo = programService.getWithCache(programId, programShowTime.getShowTime());
        }
        if (programVo == null || programVo.getPerAccountLimitPurchaseCount() == null) {
            log.error("限购配置缺失，拒绝下单 programId : {}", programId);
            throw new TicketFlowFrameException(BaseCode.CACHE_NOT_READY);
        }
        Integer perAccountLimit = programVo.getPerAccountLimitPurchaseCount();
        String accountOrderCountKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.ACCOUNT_ORDER_COUNT, programOrderCreateDto.getUserId(), programId).getRelKey();

        List<String> keys = new ArrayList<>();
        String[] data = new String[7];
        JSONArray jsonArray = new JSONArray();
        JSONArray addSeatDatajsonArray = new JSONArray();
        if (CollectionUtil.isNotEmpty(seatDtoList)) {
            keys.add("1");
            // 显式绑定购票人与座位，解决跨票档选座错配问题
            for (int i = 0; i < seatDtoList.size(); i++) {
                seatDtoList.get(i).setTicketUserId(ticketUserIdList.get(i));
            }
            Map<Long, List<SeatDto>> seatTicketCategoryDtoCount = seatDtoList.stream()
                    .collect(Collectors.groupingBy(SeatDto::getTicketCategoryId, java.util.LinkedHashMap::new, Collectors.toList()));
            for (Entry<Long, List<SeatDto>> entry : seatTicketCategoryDtoCount.entrySet()) {
                Long ticketCategoryId = entry.getKey();
                int ticketCount = entry.getValue().size();
                JSONObject jsonObject = new JSONObject();
                jsonObject.put("programTicketRemainNumberHashKey", RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION, programId, ticketCategoryId).getRelKey());
                jsonObject.put("ticketCategoryId", ticketCategoryId);
                jsonObject.put("ticketCount", ticketCount);
                jsonArray.add(jsonObject);

                JSONObject seatDatajsonObject = new JSONObject();
                seatDatajsonObject.put("seatNoSoldHashKey", RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, programId, ticketCategoryId).getRelKey());
                //锁定/已售集合的 key：座位被锁后就会从未售集合里删掉，
                //Lua 失败时靠这两个 key 把“已被抢”和“不存在”区分开
                seatDatajsonObject.put("seatLockHashKey", RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, ticketCategoryId).getRelKey());
                seatDatajsonObject.put("seatSoldHashKey", RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH, programId, ticketCategoryId).getRelKey());
                seatDatajsonObject.put("seatDataList", JSON.toJSONString(entry.getValue()));
                addSeatDatajsonArray.add(seatDatajsonObject);
            }
        } else {
            // 不选座：应用层参数构造
            Long ticketCategoryId = programOrderCreateDto.getTicketCategoryId();
            Integer ticketCount = programOrderCreateDto.getTicketCount();
            JSONObject jsonObject = new JSONObject();
            jsonObject.put("programTicketRemainNumberHashKey", RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION, programId, ticketCategoryId).getRelKey());
            jsonObject.put("ticketCategoryId", ticketCategoryId);
            jsonObject.put("ticketCount", ticketCount);
            jsonArray.add(jsonObject);
            keys.add("1");
        }
        // keys 的顺序即 lua 脚本的 KEYS[n]，改顺序必须同步改 lua/programDataCreateOrderResolution.lua
        keys.add(RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH));
        keys.add(RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH));
        keys.add(String.valueOf(programOrderCreateDto.getProgramId()));
        keys.add(RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_RECORD));
        Long identifierId = uidGenerator.getUid();
        keys.add(RecordType.REDUCE.getValue() + GLIDE_LINE + identifierId + GLIDE_LINE + programOrderCreateDto.getUserId());
        keys.add(RecordType.REDUCE.getValue());
        keys.add(accountOrderCountKey);

        data[0] = JSON.toJSONString(jsonArray);
        data[2] = JSON.toJSONString(programOrderCreateDto.getTicketUserIdList().stream()
                .map(String::valueOf)
                .toList());
        data[3] = String.valueOf(perAccountLimit);
        data[4] = String.valueOf(currentPurchaseCount);
        // 派生 hash 的有效期：由演出时间决定，并保证不短于 PROGRAM_HASH_MIN_EXPIRE_SECONDS。
        // Lua 只在新建 key 时用它补设期，已有 TTL 不会被延长。
        long cacheExpireSeconds = Math.max(
                CacheTtlUtil.calculateExpireSeconds(programShowTime.getShowTime()),
                PROGRAM_HASH_MIN_EXPIRE_SECONDS);
        data[5] = String.valueOf(cacheExpireSeconds);
        data[6] = String.valueOf(cacheExpireSeconds + PROGRAM_RECORD_RETAIN_SECONDS);

        ProgramCacheCreateOrderData programCacheCreateOrderData;
        if (CollectionUtil.isNotEmpty(seatDtoList)) {
            // 选座：候选座位由用户指定，Lua 单次原子校验+锁定
            data[1] = JSON.toJSONString(addSeatDatajsonArray);
            programCacheCreateOrderData = operateProgramCacheWithRebuild(keys, data, programId,
                    getTicketCategoryList, programShowTime.getShowTime());
        } else {
            // 不选座：利用轻量排级索引在内存中极速滑动匹配（彻底消灭全量 20,000 座位传输）
            Long ticketCategoryId = programOrderCreateDto.getTicketCategoryId();
            Integer ticketCount = programOrderCreateDto.getTicketCount();
            Map<String, List<SeatVo>> rowSeatMap = seatService.getRowSeatIndex(programId, ticketCategoryId);
            if (CollectionUtil.isEmpty(rowSeatMap)) {
                seatService.listSeat(programId, ticketCategoryId,
                        CacheTtlUtil.calculateExpireSeconds(programShowTime.getShowTime()), TimeUnit.SECONDS);
                rowSeatMap = seatService.getRowSeatIndex(programId, ticketCategoryId);
            }
            // 复制一份用于本地并发重试剔除
            Map<String, List<SeatVo>> localRowSeatMap = new java.util.LinkedHashMap<>();
            if (CollectionUtil.isNotEmpty(rowSeatMap)) {
                rowSeatMap.forEach((k, v) -> localRowSeatMap.put(k, new ArrayList<>(v)));
            }

            programCacheCreateOrderData = null;
            boolean indexModified = false;
            boolean rebuiltFromNoSold = false;
            for (int attempt = 0; attempt <= autoMatchRetryTimes; attempt++) {
                List<SeatVo> matchedSeatList = matchAdjacentSeatsInRowMap(localRowSeatMap, ticketCount);
                if (matchedSeatList.size() < ticketCount && !rebuiltFromNoSold) {
                    rebuiltFromNoSold = true;
                    Map<String, List<SeatVo>> rebuiltMap = seatService.rebuildRowSeatIndexFromNoSoldHash(
                            programId, ticketCategoryId, cacheExpireSeconds);
                    if (CollectionUtil.isNotEmpty(rebuiltMap)) {
                        localRowSeatMap.clear();
                        rebuiltMap.forEach((k, v) -> localRowSeatMap.put(k, new ArrayList<>(v)));
                        indexModified = false;
                        matchedSeatList = matchAdjacentSeatsInRowMap(localRowSeatMap, ticketCount);
                    }
                }
                if (matchedSeatList.size() < ticketCount) {
                    if (indexModified) {
                        seatService.updateRowSeatIndex(programId, ticketCategoryId, localRowSeatMap, cacheExpireSeconds);
                    }
                    throw new TicketFlowFrameException(BaseCode.SEAT_OCCUPY);
                }
                JSONArray autoMatchSeatDatajsonArray = new JSONArray();
                JSONObject seatDatajsonObject = new JSONObject();
                seatDatajsonObject.put("seatNoSoldHashKey", RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, programId, ticketCategoryId).getRelKey());
                seatDatajsonObject.put("seatLockHashKey", RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, ticketCategoryId).getRelKey());
                seatDatajsonObject.put("seatSoldHashKey", RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH, programId, ticketCategoryId).getRelKey());

                List<SeatDto> matchedSeatDtoList = new ArrayList<>(matchedSeatList.size());
                for (int i = 0; i < matchedSeatList.size(); i++) {
                    SeatVo seatVo = matchedSeatList.get(i);
                    SeatDto seatDto = new SeatDto();
                    seatDto.setId(seatVo.getId());
                    seatDto.setPrice(seatVo.getPrice());
                    seatDto.setTicketCategoryId(seatVo.getTicketCategoryId());
                    seatDto.setTicketUserId(ticketUserIdList.get(i));
                    matchedSeatDtoList.add(seatDto);
                }
                seatDatajsonObject.put("seatDataList", JSON.toJSONString(matchedSeatDtoList));
                autoMatchSeatDatajsonArray.add(seatDatajsonObject);
                data[1] = JSON.toJSONString(autoMatchSeatDatajsonArray);
                programCacheCreateOrderData = operateProgramCacheWithRebuild(keys, data, programId,
                        getTicketCategoryList, programShowTime.getShowTime());
                // 仅对"候选座位被并发抢占"重试；其他错误（余票不足/价格不一致/限购等）直接失败
                if (isSeatRaceError(programCacheCreateOrderData.getCode())) {
                    // 本地排级剔除被抢占座位，继续下一轮快速匹配
                    for (SeatVo seatVo : matchedSeatList) {
                        List<SeatVo> rowList = localRowSeatMap.get(String.valueOf(seatVo.getRowCode()));
                        if (rowList != null) {
                            rowList.removeIf(s -> Objects.equals(s.getId(), seatVo.getId()));
                        }
                    }
                    indexModified = true;
                    log.info("自动匹配座位被并发抢占 重试中 节目id : {} 票档id : {} 尝试次数 : {}", programId, ticketCategoryId, attempt + 1);
                    continue;
                }
                if (Objects.equals(programCacheCreateOrderData.getCode(), BaseCode.SUCCESS.getCode())) {
                    for (SeatVo seatVo : matchedSeatList) {
                        List<SeatVo> rowList = localRowSeatMap.get(String.valueOf(seatVo.getRowCode()));
                        if (rowList != null) {
                            rowList.removeIf(s -> Objects.equals(s.getId(), seatVo.getId()));
                        }
                    }
                    indexModified = true;
                }
                break;
            }
            if (indexModified) {
                seatService.updateRowSeatIndex(programId, ticketCategoryId, localRowSeatMap, cacheExpireSeconds);
            }
        }
        if (!Objects.equals(programCacheCreateOrderData.getCode(), BaseCode.SUCCESS.getCode())) {
            throw new TicketFlowFrameException(Objects.requireNonNull(BaseCode.getRc(programCacheCreateOrderData.getCode())));
        }
        return new CreateOrderTemporaryData(identifierId, programCacheCreateOrderData.getPurchaseSeatList());
    }

    /**
     * 执行下单 Lua；遇到「座位/余票缓存整段缺失」(40039) 时重建一次缓存并重试一次。
     * <p>
     * 40039 是缓存重建窗口，不是业务失败：缓存过期、被 reset、Redis 重启后，该票档的
     * 座位三区 hash 与余票 hash 会整段消失，而数据库里座位仍是「未售」，Lua 会把每个座位
     * 都判成 SEAT_NOT_EXIST(40001)、把每张票都判成「票档不存在」(40010)，下单直接失败。
     * <p>
     * 重建复用 {@link #ensureTicketCategoryCache}：它只在座位三区 hash 全不存在时才回写数据库，
     * 所以不会把「已锁定但还没支付」的座位复活（那是超卖）。重试只做一次——第二次仍是 40039
     * 说明问题不在缓存，按真实错误码交给调用方。
     */
    private ProgramCacheCreateOrderData operateProgramCacheWithRebuild(List<String> keys, String[] data,
            Long programId, List<TicketCategoryVo> ticketCategoryList, Date showTime) {
        ProgramCacheCreateOrderData programCacheCreateOrderData =
                programCacheCreateOrderOperate.programCacheOperate(keys, data);
        if (!Objects.equals(programCacheCreateOrderData.getCode(), BaseCode.CACHE_NOT_READY.getCode())) {
            return programCacheCreateOrderData;
        }
        log.warn("下单时座位/余票缓存整段缺失，重建缓存后重试一次 节目id : {}", programId);
        for (TicketCategoryVo ticketCategory : ticketCategoryList) {
            ensureTicketCategoryCache(programId, ticketCategory.getId(), showTime);
        }
        return programCacheCreateOrderOperate.programCacheOperate(keys, data);
    }

    /**
     * 候选座位被并发订单抢占的错误码：座位不存在(40001)、已锁定(40002)、已售出(40003)。
     */
    private boolean isSeatRaceError(Integer code) {
        return Objects.equals(code, BaseCode.SEAT_NOT_EXIST.getCode())
                || Objects.equals(code, BaseCode.SEAT_LOCK.getCode())
                || Objects.equals(code, BaseCode.SEAT_SOLD.getCode());
    }

    /**
     * 同步创建订单并发送延迟取消消息。
     * 构建订单参数 → RPC 调 order-service 建单 → 投递延迟队列（超时未支付自动取消）
     */
    private String doCreate(ProgramOrderCreateDto programOrderCreateDto, List<SeatVo> purchaseSeatList,
                            Integer orderVersion, Long identifierId) {
        OrderCreateDto orderCreateDto = buildCreateOrderParam(programOrderCreateDto.getProgramId(),
                programOrderCreateDto.getUserId(), programOrderCreateDto.getTicketUserIdList().size(),
                purchaseSeatList, orderVersion);
        // V1 同步链路必须在 DTO 上带记录标识：对账靠它把订单与 Redis 流水对上。
        // 旧实现只在 V2 的 MQ 上补 identifierId，V1 落库的订单 identifier_id 为 null，
        // 对账键退化成 reduce_null_<userId>，解析失败会把整轮对账打挂。
        orderCreateDto.setIdentifierId(identifierId);
        BusinessMetrics.increment(meterRegistry, Metrics.ORDER_ACCEPT_TOTAL,
                Metrics.VERSION, String.valueOf(orderVersion));

        String orderNumber = createOrderByRpc(orderCreateDto, purchaseSeatList);

        DelayOrderCancelDto delayOrderCancelDto = new DelayOrderCancelDto();
        delayOrderCancelDto.setProgramId(programOrderCreateDto.getProgramId());
        delayOrderCancelDto.setOrderNumber(orderCreateDto.getOrderNumber());
        delayOrderCancelSend.sendMessage(delayOrderCancelDto);

        return orderNumber;
    }

    /**
     * 异步创建订单路径（V2 策略的锁外发送段）。
     * <p>
     * Lua 扣减已在调用方（锁内）完成，这里负责构建参数 + Kafka 发送建单消息 + 投递延迟取消队列，
     * 把 Kafka 同步等待发送确认移出锁，缩短锁持有时间、降低锁竞争失败率。
     * <p>
     * 步骤：
     * 1. 构建订单参数
     * 2. 异步写入节目对账记录
     * 3. 发送 Kafka 建单消息，由 order-service 异步落库
     * 4. 投递延迟取消消息，超时未支付后自动取消订单
     */
    public String createNewAsyncAfterLock(ProgramOrderCreateDto programOrderCreateDto,
                                          CreateOrderTemporaryData createOrderTemporaryData,
                                          Integer orderVersion) {

        // 第一阶段：构建订单参数。
        // 此时 Redis 中的座位已经锁定成功，这里根据用户、节目、座位等信息
        // 组装真正要创建的订单数据，同时生成订单号。
        List<SeatVo> purchaseSeatList = createOrderTemporaryData.getPurchaseSeatList().stream()
                .map(this::convertToSeatVo)
                .collect(Collectors.toList());
        OrderCreateDto orderCreateDto;
        try {
            orderCreateDto = buildCreateOrderParam(
                    programOrderCreateDto.getProgramId(),
                    programOrderCreateDto.getUserId(),
                    programOrderCreateDto.getTicketUserIdList().size(),
                    purchaseSeatList,
                    orderVersion);
        } catch (RuntimeException e) {
            // Lua 已经扣减 Redis 余票并锁定座位；如果这里因为节目缓存缺失/人数不一致等
            // 失败，必须有补偿，否则座位和库存会永久卡在 Redis 里（A 基线 1/655 的 40000 泄漏）。
            rollbackAfterPostDeductFailure(programOrderCreateDto, purchaseSeatList, e);
            throw e;
        }

        // 将订单参数转换成 Kafka 建单消息，并补充本次 Redis 操作对应的唯一标识。
        // identifierId 后续用于节目库存变更、消息记录以及对账定位。
        OrderCreateMq orderCreateMq = new OrderCreateMq();
        BeanUtil.copyProperties(orderCreateDto, orderCreateMq);
        orderCreateMq.setIdentifierId(createOrderTemporaryData.getIdentifierId());
        BusinessMetrics.increment(meterRegistry, Metrics.ORDER_ACCEPT_TOTAL,
                Metrics.VERSION, String.valueOf(orderVersion));

        // 第二阶段：异步写入节目对账记录。
        // Redis Lua 已经完成座位锁定和余票扣减，需要留下对应的变更记录，
        // 后续可以根据这条记录校验 Redis 与数据库之间的数据是否一致。
        //
        // 正常情况下异步执行，不阻塞当前下单线程；
        // 如果线程池已经饱和，则降级为同步执行，避免对账记录直接丢失。
        try {
            PROGRAM_RECORD_TASK_EXECUTOR.execute(
                    () -> createProgramRecordTask(orderCreateMq.getProgramId()));
        } catch (Exception e) {
            log.warn("节目对账记录任务提交失败，跳过主线程同步插入 programId : {}",
                    orderCreateMq.getProgramId(), e);
        }

        // 第三阶段：发送 Kafka 建单消息。
        // 当前线程只负责把建单请求发送到 Kafka，不直接操作订单数据库。
        // 后续由 order-service 消费消息，完成订单、购票人等数据的实际落库。
        String orderNumber = createOrderByMq(
                orderCreateMq,
                createOrderTemporaryData.getPurchaseSeatList());

        // 第四阶段：投递延迟取消消息。
        // 订单虽然已经进入异步创建流程，但此时用户还没有完成支付，
        // 因此需要同时设置超时取消机制，避免锁定的座位和余票长期占用。
        DelayOrderCancelDto delayOrderCancelDto = new DelayOrderCancelDto();
        delayOrderCancelDto.setProgramId(orderCreateDto.getProgramId());
        delayOrderCancelDto.setOrderNumber(orderCreateDto.getOrderNumber());

        // 到达指定延迟时间后，由延迟队列消费者触发订单取消，
        // 进一步执行座位释放、余票回补等操作。
        delayOrderCancelSend.sendMessage(delayOrderCancelDto);

        // 返回订单号，供上层流程继续处理。
        return orderNumber;
    }

    /**
     * Lua 扣减成功、但后续构建订单参数失败时的补偿。
     * <p>
     * 只回滚 Redis 侧的座位锁定 + 余票 + 单账号计数；此时还没有订单号，
     * 不能写 DISCARD_ORDER（该结构需要 OrderCreateMq/orderNumber），
     * 回滚失败只能记录日志交给人工/对账排查。
     */
    private void rollbackAfterPostDeductFailure(ProgramOrderCreateDto programOrderCreateDto,
                                                 List<SeatVo> purchaseSeatList,
                                                 RuntimeException cause) {
        log.error("下单 Lua 扣减后构建订单参数失败，回滚 Redis 座位/余票 programId : {} userId : {} error : {}",
                programOrderCreateDto.getProgramId(), programOrderCreateDto.getUserId(), cause.getMessage(), cause);
        try {
            rollbackProgramCache(programOrderCreateDto.getProgramId(), purchaseSeatList,
                    OrderStatus.CANCEL);
            rollbackAccountLimit(programOrderCreateDto.getUserId(), programOrderCreateDto.getProgramId(),
                    purchaseSeatList.size());
        } catch (Exception rollbackEx) {
            log.error("下单 Lua 扣减后回滚失败 需人工处理 programId : {} userId : {} seatIds : {}",
                    programOrderCreateDto.getProgramId(), programOrderCreateDto.getUserId(),
                    purchaseSeatList.stream().map(SeatVo::getId).toList(), rollbackEx);
        }
    }

    /**
     * 创建节目记录任务（异步执行）。
     * 供 ReconciliationTask 对账使用，记录订单变更痕迹。
     * <p>
     * 包级可见：唯一的生产调用点是本类的异步提交，它不是一个对外能力。
     *
     * @param programId 节目 ID
     */
    void createProgramRecordTask(Long programId) {
        ProgramRecordTask programRecordTask = new ProgramRecordTask();
        programRecordTask.setId(uidGenerator.getUid());
        programRecordTask.setProgramId(programId);
        programRecordTask.setCreateTime(DateUtils.now());
        programRecordTask.setEditTime(DateUtils.now());
        programRecordTaskMapper.insert(programRecordTask);
    }

    /**
     * 构建订单参数（V1 同步 / V2 异步共用）。
     * 从缓存获取节目信息，计算总价，逐购票人组装座位与票价信息。
     */
    private OrderCreateDto buildCreateOrderParam(Long programId, Long userId, int ticketUserCount,
                                                 List<SeatVo> purchaseSeatList,
                                                 Integer orderVersion) {
        // 购票人数与锁定座位数必须一一对应，不一致按业务异常抛出（避免按索引取座位越界）
        if (ticketUserCount != purchaseSeatList.size()) {
            throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
        }
        ProgramVo programVo = programService.getProgramAndShowLocalOnly(programId);
        OrderCreateDto orderCreateDto = new OrderCreateDto();
        orderCreateDto.setOrderNumber(uidGenerator.getOrderNumber(userId));
        orderCreateDto.setProgramId(programId);
        orderCreateDto.setProgramItemPicture((programVo.getItemPicture() == null || programVo.getItemPicture().trim().isEmpty()) ? "https://ticketflow.com/pic/default.jpg" : programVo.getItemPicture());
        orderCreateDto.setUserId(userId);
        orderCreateDto.setProgramTitle(programVo.getTitle());
        orderCreateDto.setProgramPlace(programVo.getPlace());
        orderCreateDto.setProgramShowTime(programVo.getShowTime());
        orderCreateDto.setProgramPermitChooseSeat(programVo.getPermitChooseSeat());
        BigDecimal databaseOrderPrice =
                purchaseSeatList.stream().map(SeatVo::getPrice).reduce(BigDecimal.ZERO, BigDecimal::add);
        orderCreateDto.setOrderPrice(databaseOrderPrice);
        orderCreateDto.setCreateOrderTime(DateUtils.now());
        orderCreateDto.setOrderVersion(orderVersion);

        List<OrderTicketUserCreateDto> orderTicketUserCreateDtoList = new ArrayList<>();
        for (SeatVo seatVo : purchaseSeatList) {
            if (seatVo == null) {
                throw new TicketFlowFrameException(BaseCode.SEAT_NOT_EXIST);
            }
            OrderTicketUserCreateDto orderTicketUserCreateDto = new OrderTicketUserCreateDto();
            orderTicketUserCreateDto.setOrderNumber(orderCreateDto.getOrderNumber());
            orderTicketUserCreateDto.setProgramId(programId);
            orderTicketUserCreateDto.setUserId(userId);
            orderTicketUserCreateDto.setTicketUserId(seatVo.getTicketUserId());
            orderTicketUserCreateDto.setSeatId(seatVo.getId());
            orderTicketUserCreateDto.setSeatInfo(seatVo.getRowCode() + "排" + seatVo.getColCode() + "列");
            orderTicketUserCreateDto.setTicketCategoryId(seatVo.getTicketCategoryId());
            orderTicketUserCreateDto.setOrderPrice(seatVo.getPrice());
            orderTicketUserCreateDto.setCreateOrderTime(DateUtils.now());
            orderTicketUserCreateDtoList.add(orderTicketUserCreateDto);
        }

        orderCreateDto.setOrderTicketUserCreateDtoList(orderTicketUserCreateDtoList);

        return orderCreateDto;
    }

    /**
     * 通过 RPC 调用 order-service 创建订单。
     * 失败时自动回滚 Redis 缓存（释放已锁座位、恢复余票）。
     */
    private String createOrderByRpc(OrderCreateDto orderCreateDto, List<SeatVo> purchaseSeatList) {
        ApiResponse<String> createOrderResponse = orderClient.create(orderCreateDto);
        if (!Objects.equals(createOrderResponse.getCode(), BaseCode.SUCCESS.getCode())) {
            log.error("创建订单失败 需人工处理 orderCreateDto : {}", JSON.toJSONString(orderCreateDto));
            rollbackProgramCache(orderCreateDto.getProgramId(), purchaseSeatList, OrderStatus.CANCEL);
            rollbackAccountLimit(orderCreateDto.getUserId(), orderCreateDto.getProgramId(), purchaseSeatList.size());
            throw new TicketFlowFrameException(createOrderResponse);
        }
        return createOrderResponse.getData();
    }

    /**
     * 通过 Kafka 发送建单消息。
     * 等待发送确认；超时（KAFKA_SEND_AWAIT_MS）降级为已受理并写 PENDING 待确认队列（不抛异常），
     * 订单终态由 PENDING 对账任务裁决；发送失败仍回滚 Redis 缓存并上抛。
     */
    private String createOrderByMq(OrderCreateMq orderCreateMq, List<PurchaseSeat> purchaseSeatList) {
        final String orderNumber = String.valueOf(orderCreateMq.getOrderNumber());
        final java.util.concurrent.atomic.AtomicReference<TicketFlowFrameException> sendFailureRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean degradedToPending = new java.util.concurrent.atomic.AtomicBoolean(false);
        createOrderSend.sendMessage(JSON.toJSONString(orderCreateMq), sendResult -> {
            log.info("创建订单kafka发送消息成功 topic : {}", sendResult.getRecordMetadata().topic());
            latch.countDown();
        }, ex -> {
            log.error("创建订单kafka发送消息失败 error", ex);
            if (degradedToPending.get()) {
                // 超时状态机拦截：主线程已超时降级为"已受理并写入 PENDING"，
                // 严禁在此就地回滚 Redis 座位！避免导致用户已下单但库存被放跑，统一交由 PENDING 对账任务最终安全裁决
                log.warn("Kafka在超时降级后收到失败响应，交由PENDING对账任务处理，跳过即时回滚 orderNumber: {}",
                        orderCreateMq.getOrderNumber(), ex);
                latch.countDown();
                return;
            }
            List<SeatVo> purchaseSeatVoList = purchaseSeatList.stream()
                    .map(this::convertToSeatVo)
                    .collect(Collectors.toList());
            try {
                // 幂等保护：仅当座位仍在锁定集合时才回滚。
                if (isSeatStillLocked(orderCreateMq, purchaseSeatVoList)) {
                    rollbackProgramCache(orderCreateMq.getProgramId(), purchaseSeatVoList, OrderStatus.CANCEL);
                    rollbackAccountLimit(orderCreateMq.getUserId(), orderCreateMq.getProgramId(), purchaseSeatVoList.size());
                } else {
                    log.info("创建订单kafka发送失败但座位已不在锁定状态 跳过回滚 orderNumber : {}",
                            orderCreateMq.getOrderNumber());
                }
            } catch (Exception rollbackEx) {
                // 回滚失败不能上抛：写入 DISCARD_ORDER 留痕，由对账任务 discardOrderCompensation 兜底
                log.error("创建订单kafka发送失败后回滚缓存异常 写入DISCARD_ORDER待对账 programId : {} orderNumber : {}",
                        orderCreateMq.getProgramId(), orderCreateMq.getOrderNumber(), rollbackEx);
                try {
                    redisCache.leftPushForList(RedisKeyBuild.createRedisKey(RedisKeyManage.DISCARD_ORDER,
                            orderCreateMq.getProgramId()), buildRollbackFailDiscardOrder(orderCreateMq, rollbackEx));
                } catch (Exception discardEx) {
                    log.error("写入DISCARD_ORDER失败 需人工处理 programId : {} orderNumber : {}",
                            orderCreateMq.getProgramId(), orderCreateMq.getOrderNumber(), discardEx);
                }
            }
            sendFailureRef.set(new TicketFlowFrameException(ex));
            latch.countDown();
        });
        try {
            if (!latch.await(KAFKA_SEND_AWAIT_MS, TimeUnit.MILLISECONDS)) {
                // 超时降级接管
                degradedToPending.set(true);
                log.warn("创建订单kafka发送消息等待超时 降级为已受理 orderNumber : {}", orderCreateMq.getOrderNumber());
                writePendingOrder(orderCreateMq);
                return orderNumber;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            degradedToPending.set(true);
            log.error("createOrderByMq InterruptedException 降级为已受理 orderNumber : {}", orderCreateMq.getOrderNumber(), e);
            writePendingOrder(orderCreateMq);
            return orderNumber;
        }
        TicketFlowFrameException failure = sendFailureRef.get();
        if (Objects.nonNull(failure)) {
            throw failure;
        }
        return orderNumber;
    }

    /**
     * 安全回退单账号限购配额（Lua 原子执行，下限 0 且保留原 TTL）。
     */
    private void rollbackAccountLimit(Long userId, Long programId, int count) {
        if (userId == null || programId == null || count <= 0) {
            return;
        }
        try {
            RedisKeyBuild key = RedisKeyBuild.createRedisKey(RedisKeyManage.ACCOUNT_ORDER_COUNT, userId, programId);
            redisCache.executeScript(SAFE_DECR_ACCOUNT_ORDER_COUNT_SCRIPT,
                    List.of(key.getRelKey()), String.valueOf(count));
        } catch (Exception e) {
            log.warn("回退单账号限购配额异常 userId:{} programId:{}", userId, programId, e);
        }
    }

    /**
     * 写入 PENDING 待确认队列：请求侧发送超时降级时留痕，
     * 供 order-service 对账任务扫描后裁决（建单成功移除 / 未建单回滚座位）。
     */
    private void writePendingOrder(OrderCreateMq orderCreateMq) {
        try {
            redisCache.leftPushForList(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_CREATE_PENDING,
                    orderCreateMq.getProgramId()), new PendingOrder(orderCreateMq));
        } catch (Exception e) {
            // PENDING 写入失败不能上抛：主路径已降级为成功，缺失留痕由 Redis 座位锁死时限 + 人工对账兜底
            log.error("创建订单kafka发送超时后写入 PENDING 失败 需人工处理 orderNumber : {}",
                    orderCreateMq.getOrderNumber(), e);
        }
    }

    /**
     * 判断订单座位是否仍处于 Redis 锁定集合（发送失败回调的回滚守卫）。
     * <p>
     * 场景：发送超时降级为已受理（写 PENDING）后，PENDING 补偿可能已把座位回滚（幂等），
     * 若迟到的失败回调仍无条件反向恢复，余票会被二次回补（超卖）。
     * 因此回滚前先确认至少有一个座位仍在锁定集合，不在则说明已被其他路径回滚，跳过。
     */
    private boolean isSeatStillLocked(OrderCreateMq orderCreateMq, List<SeatVo> purchaseSeatVoList) {
        try {
            Map<Long, List<SeatVo>> seatVoMap = purchaseSeatVoList.stream()
                    .collect(Collectors.groupingBy(SeatVo::getTicketCategoryId));
            for (Entry<Long, List<SeatVo>> entry : seatVoMap.entrySet()) {
                List<SeatVo> lockedSeats = redisCache.multiGetForHash(
                        RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH,
                                orderCreateMq.getProgramId(), entry.getKey()),
                        entry.getValue().stream().map(SeatVo::getId).map(String::valueOf).collect(Collectors.toList()),
                        SeatVo.class);
                if (CollectionUtil.isNotEmpty(lockedSeats)) {
                    return true;
                }
            }
        } catch (Exception e) {
            // 查询失败时保守回滚（多数场景座位仍在锁定集合），回滚 Lua 本身 hdel/hset 幂等
            log.warn("查询座位锁定状态失败 按保守回滚处理 orderNumber : {}", orderCreateMq.getOrderNumber(), e);
            return true;
        }
        return false;
    }

    /**
     * 构建"回滚失败待补偿订单"，由对账任务 discardOrderCompensation 反序列化后执行幂等回滚。
     */
    private DiscardOrder buildRollbackFailDiscardOrder(OrderCreateMq orderCreateMq, Exception rollbackEx) {
        return new DiscardOrder(orderCreateMq, DiscardOrderReason.ROLLBACK_FAIL.getCode(),
                String.valueOf(rollbackEx.getMessage()));
    }

    /**
     * 更新 Redis 中的座位与余票数据。
     * 下单时座位从未售区移至锁定区并扣减余票；取消时反向恢复。
     * 通过 Lua 脚本保证多个 Hash 操作的原子性。
     */
    private void rollbackProgramCache(Long programId, List<SeatVo> seatVoList, OrderStatus orderStatus) {
        if (!(Objects.equals(orderStatus.getCode(), OrderStatus.NO_PAY.getCode()) ||
                Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode()))) {
            throw new TicketFlowFrameException(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT);
        }
        List<String> keys = new ArrayList<>();
        keys.add("#");

        String[] data = new String[4];
        Map<Long, Long> ticketCategoryCountMap =
                seatVoList.stream().collect(Collectors.groupingBy(SeatVo::getTicketCategoryId, Collectors.counting()));
        JSONArray jsonArray = new JSONArray();
        ticketCategoryCountMap.forEach((k, v) -> {
            JSONObject jsonObject = new JSONObject();
            jsonObject.put("programTicketRemainNumberHashKey", RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION, programId, k).getRelKey());
            jsonObject.put("ticketCategoryId", String.valueOf(k));
            if (Objects.equals(orderStatus.getCode(), OrderStatus.NO_PAY.getCode())) {
                jsonObject.put("count", "-" + v);
            } else if (Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode())) {
                jsonObject.put("count", v);
            }
            jsonArray.add(jsonObject);
        });
        Map<Long, List<SeatVo>> seatVoMap =
                seatVoList.stream().collect(Collectors.groupingBy(SeatVo::getTicketCategoryId));
        JSONArray delSeatIdjsonArray = new JSONArray();
        JSONArray addSeatDatajsonArray = new JSONArray();
        seatVoMap.forEach((k, v) -> {
            JSONObject delSeatIdjsonObject = new JSONObject();
            JSONObject seatDatajsonObject = new JSONObject();
            String seatHashKeyDel = "";
            String seatHashKeyAdd = "";
            if (Objects.equals(orderStatus.getCode(), OrderStatus.NO_PAY.getCode())) {
                seatHashKeyDel = (RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, programId, k).getRelKey());
                seatHashKeyAdd = (RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, k).getRelKey());
                for (SeatVo seatVo : v) {
                    seatVo.setSellStatus(SellStatus.LOCK.getCode());
                }
            } else if (Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode())) {
                seatHashKeyDel = (RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, k).getRelKey());
                seatHashKeyAdd = (RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, programId, k).getRelKey());
                for (SeatVo seatVo : v) {
                    seatVo.setSellStatus(SellStatus.NO_SOLD.getCode());
                }
            }
            delSeatIdjsonObject.put("seatHashKeyDel", seatHashKeyDel);
            delSeatIdjsonObject.put("seatIdList", v.stream().map(SeatVo::getId).map(String::valueOf).collect(Collectors.toList()));
            delSeatIdjsonArray.add(delSeatIdjsonObject);
            seatDatajsonObject.put("seatHashKeyAdd", seatHashKeyAdd);
            List<String> seatDataList = new ArrayList<>();
            for (SeatVo seatVo : v) {
                seatDataList.add(String.valueOf(seatVo.getId()));
                seatDataList.add(JSON.toJSONString(seatVo));
            }
            seatDatajsonObject.put("seatDataList", seatDataList);
            addSeatDatajsonArray.add(seatDatajsonObject);
        });

        data[0] = JSON.toJSONString(jsonArray);
        data[1] = JSON.toJSONString(delSeatIdjsonArray);
        data[2] = JSON.toJSONString(addSeatDatajsonArray);
        data[3] = String.valueOf(resolveProgramHashExpireSeconds(programId));
        programCacheRollbackOperate.programCacheOperate(keys, data);
    }

    /**
     * 计算座位/余票派生 hash 的有效期（秒）。
     * <p>
     * 回滚/取消链路必须足够健壮：查不到演出时间时退化为最短安全值，而不是让整条回滚因为算不出 TTL 而失败。
     *
     * @param programId 节目 id
     * @return 有效期秒数，恒大于 0
     */
    private long resolveProgramHashExpireSeconds(Long programId) {
        try {
            ProgramShowTime programShowTime =
                    programShowTimeService.getShowTime(programId);
            return Math.max(CacheTtlUtil.calculateExpireSeconds(programShowTime.getShowTime()),
                    PROGRAM_HASH_MIN_EXPIRE_SECONDS);
        } catch (Exception e) {
            log.warn("计算节目派生缓存有效期失败，回退最短安全值 programId : {}", programId, e);
            return PROGRAM_HASH_MIN_EXPIRE_SECONDS;
        }
    }
}