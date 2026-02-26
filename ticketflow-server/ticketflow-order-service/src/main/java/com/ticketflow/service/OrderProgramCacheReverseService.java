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
import com.ticketflow.service.domain.SeatIdAndTicketUserIdDomain;
import com.ticketflow.dto.OrderTicketUserCreateDto;
import com.ticketflow.dto.ProgramOperateDataDto;
import com.ticketflow.dto.TicketCategoryCountDto;
import com.ticketflow.entity.Order;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.enums.RecordType;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.OrderMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.messaging.DelayOperateProgramDataSend;
import com.ticketflow.vo.SeatVo;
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
 * 并按订单版本决定 DB 侧由谁收敛（V1 走延迟消息，V2 走 outbox）。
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
    private final DelayOperateProgramDataSend delayOperateProgramDataSend;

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
     * @param orderVersion 见 ProgramOrderVersion：V1=1, V2=2
     */
    public void syncProgramCache(Long programId, Map<Long, List<Long>> seatMap, OrderStatus orderStatus, Long identifierId, Long userId,
                                                   List<SeatIdAndTicketUserIdDomain> seatIdAndTicketUserIdDomainList,
                                                   Integer orderVersion) {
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
        List<TicketCategoryCountDto> ticketCategoryCountDtoList = new ArrayList<>(seatVoMap.size());
        List<Long> unLockSeatIdList = new ArrayList<>();
        seatVoMap.forEach((k, v) -> {
            TicketCategoryCountDto ticketCategoryCountDto = new TicketCategoryCountDto();
            ticketCategoryCountDto.setTicketCategoryId(k);
            ticketCategoryCountDto.setCount((long) v.size());
            ticketCategoryCountDtoList.add(ticketCategoryCountDto);
            unLockSeatIdList.addAll(v.stream().map(SeatVo::getId).toList());
        });

        ProgramOperateDataDto programOperateDataDto = new ProgramOperateDataDto();
        programOperateDataDto.setProgramId(programId);
        programOperateDataDto.setOrderNumber(identifierId);
        programOperateDataDto.setSeatIdList(unLockSeatIdList);
        programOperateDataDto.setTicketCategoryCountDtoList(ticketCategoryCountDtoList);
        programOperateDataDto.setOrderVersion(orderVersion);

        executeProgramCacheReverseLua(programId, seatVoMap, orderStatus, identifierId, userId,
                seatIdAndTicketUserIdDomainList);

        // 如果创建订单版本是 V1
        if (!orderVersion.equals(ProgramOrderVersion.V2_VERSION.getValue())) {
            if (Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode())) {
                programOperateDataDto.setSellStatus(SellStatus.SOLD.getCode());
                if (!delayOperateProgramDataSend.sendMessage(JSON.toJSONString(programOperateDataDto))) {
                    // V1 没有 DB 侧 outbox 兜底：消息没进队列，节目服务 DB 就永久停在
                    // 「座位未售、余票没减」，订单侧却已经支付，只能人工按订单号补数据。
                    log.error("支付后节目数据延迟消息投递失败，节目服务 DB 可能未收敛，需人工核对 orderNumber : {} programId : {}",
                            identifierId, programId);
                }
            } else if (Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode())) {
                programOperateDataDto.setSellStatus(SellStatus.NO_SOLD.getCode());
                if (!delayOperateProgramDataSend.sendMessage(JSON.toJSONString(programOperateDataDto))) {
                    // 取消订单未投递成功时记录日志，提醒人工核对或由补偿任务收敛
                    log.error("取消后节目数据延迟消息投递失败，节目服务 DB 可能未收敛，需人工核对 orderNumber : {} programId : {}",
                            identifierId, programId);
                }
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
        // 订单已存在（消息重放等）不执行回滚，避免释放已建订单的座位
        Long orderCount = orderMapper.selectCount(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, orderCreateMq.getOrderNumber()));
        if (orderCount > 0) {
            log.info("丢弃订单回滚跳过 订单已存在 订单号 : {}", orderCreateMq.getOrderNumber());
            return;
        }
        List<OrderTicketUserCreateDto> orderTicketUserCreateDtoList = orderCreateMq.getOrderTicketUserCreateDtoList();
        // 若 DB 已经被锁定过（例如网络抖动重试后被丢弃），必须反向恢复 DB 座位与库存
        RedisKeyBuild lockRecordKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_ORDER_LOCK_RECORD,
                orderCreateMq.getProgramId(),
                orderCreateMq.getOrderNumber());
        if (Boolean.TRUE.equals(redisCache.hasKey(lockRecordKey))) {
            try {
                ProgramOperateDataDto operateDto = new ProgramOperateDataDto();
                operateDto.setProgramId(orderCreateMq.getProgramId());
                operateDto.setOrderNumber(orderCreateMq.getOrderNumber());
                operateDto.setOrderVersion(orderCreateMq.getOrderVersion());
                operateDto.setSellStatus(SellStatus.NO_SOLD.getCode());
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
                }
            } catch (Exception e) {
                log.error("丢弃订单回滚DB座位异常 订单号 : {}", orderCreateMq.getOrderNumber(), e);
            } finally {
                redisCache.del(lockRecordKey);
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
            return;
        }
        List<SeatIdAndTicketUserIdDomain> seatIdAndTicketUserIdDomainList = new ArrayList<>();
        for (OrderTicketUserCreateDto orderTicketUserCreateDto : orderTicketUserCreateDtoList) {
            seatIdAndTicketUserIdDomainList.add(new SeatIdAndTicketUserIdDomain(orderTicketUserCreateDto.getSeatId(),
                    orderTicketUserCreateDto.getTicketUserId()));
        }
        executeProgramCacheReverseLua(
                orderCreateMq.getProgramId(),
                seatVoMap,
                OrderStatus.CANCEL,
                orderCreateMq.getIdentifierId(),
                orderCreateMq.getUserId(),
                seatIdAndTicketUserIdDomainList);
        log.info("丢弃订单回滚Redis座位完成 订单号 : {}", orderCreateMq.getOrderNumber());
    }

    /**
     * 统一构造并执行 OrderProgramDataResolution.lua（支付/取消与丢弃订单回滚共用）。
     */
    private void executeProgramCacheReverseLua(Long programId,
                                               Map<Long, List<SeatVo>> seatVoMap,
                                               OrderStatus orderStatus,
                                               Long identifierId,
                                               Long userId,
                                               List<SeatIdAndTicketUserIdDomain> seatIdAndTicketUserIdDomainList) {
        JSONArray jsonArray = new JSONArray();
        JSONArray addSeatDatajsonArray = new JSONArray();
        JSONArray unLockSeatIdjsonArray = new JSONArray();
        boolean cancel = Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode());
        seatVoMap.forEach((k, v) -> {
            JSONObject unLockSeatIdjsonObject = new JSONObject();
            unLockSeatIdjsonObject.put("programSeatLockHashKey", RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, k).getRelKey());
            unLockSeatIdjsonObject.put("unLockSeatIdList", v.stream()
                    .map(SeatVo::getId).map(String::valueOf).collect(Collectors.toList()));
            unLockSeatIdjsonArray.add(unLockSeatIdjsonObject);
            JSONObject seatDatajsonObject = new JSONObject();
            String seatHashKeyAdd = "";
            if (cancel) {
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
            List<String> seatDataList = new ArrayList<>();
            for (SeatVo seatVo : v) {
                seatDataList.add(String.valueOf(seatVo.getId()));
                seatDataList.add(JSON.toJSONString(seatVo));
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
        String recordType = cancel ? RecordType.INCREASE.getValue() : RecordType.CHANGE_STATUS.getValue();
        keys.add(recordType + GLIDE_LINE + identifierId + GLIDE_LINE + userId);
        keys.add(recordType);
        Object[] data = new String[6];
        data[0] = JSON.toJSONString(unLockSeatIdjsonArray);
        data[1] = JSON.toJSONString(addSeatDatajsonArray);
        data[2] = JSON.toJSONString(jsonArray);
        data[3] = JSON.toJSONString(seatIdAndTicketUserIdDomainList);
        data[4] = String.valueOf(PROGRAM_HASH_EXPIRE_SECONDS);
        data[5] = String.valueOf(PROGRAM_RECORD_EXPIRE_SECONDS);
        orderProgramCacheRollbackOperate.programCacheReverseOperate(keys, data);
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
        RedisKeyBuild lockKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, ticketCategoryId);
        RedisKeyBuild targetKey = cancel
                ? RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, programId, ticketCategoryId)
                : RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH, programId, ticketCategoryId);
        RedisKeyBuild oppositeKey = cancel
                ? RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH, programId, ticketCategoryId)
                : RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, programId, ticketCategoryId);
        int fallbackCount = 0;
        int skippedCount = 0;
        for (Long seatId : seatIdList) {
            if (Objects.isNull(seatId)) {
                continue;
            }
            String hashKey = String.valueOf(seatId);
            SeatVo seatVo = null;
            try {
                seatVo = redisCache.getForHash(lockKey, hashKey, SeatVo.class);
                if (Objects.isNull(seatVo)) {
                    seatVo = redisCache.getForHash(targetKey, hashKey, SeatVo.class);
                }
                if (Objects.isNull(seatVo) && Objects.nonNull(redisCache.getForHash(oppositeKey, hashKey, SeatVo.class))) {
                    // 座位已被对立区占用：本次操作不能覆盖它
                    skippedCount++;
                    continue;
                }
            } catch (Exception e) {
                // Redis 读失败按「查不到」处理：下面会用订单座位兜底，不让整条取消/支付链因为读缓存而失败
                log.warn("读取座位缓存失败，改用订单座位兜底 programId : {} ticketCategoryId : {} seatId : {}",
                        programId, ticketCategoryId, seatId, e);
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