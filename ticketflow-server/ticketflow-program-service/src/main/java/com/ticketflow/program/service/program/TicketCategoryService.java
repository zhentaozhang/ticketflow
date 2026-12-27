package com.ticketflow.program.service.program;


import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollectionUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.dto.TicketCategoryListDto;
import com.ticketflow.program.entity.TicketCategory;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.program.mapper.TicketCategoryMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.program.util.CacheTtlUtil;
import com.ticketflow.concurrency.SingleFlight;
import com.ticketflow.program.cache.local.LocalCacheTicketCategory;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.contract.vo.TicketCategoryDetailVo;
import com.ticketflow.contract.vo.TicketCategoryVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.ticketflow.constant.DistributedLockConstants.GET_REMAIN_NUMBER_LOCK;
import static com.ticketflow.constant.DistributedLockConstants.GET_TICKET_CATEGORY_LOCK;

/**
 * 票档服务核心逻辑。
 *   缓存查询：Caffeine（按 programId）+ Redis（最新余票数）
 *   余票更新：下单时 Lua HINCRBY 扣减，取消/退款时 Lua 原子回补（支付不改余票）
 *   管理端：票档新增、批量禁用
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TicketCategoryService {

    /** 余票 hash 回填兜底 TTL，避免只读预热后 key 永久驻留。 */
    private static final long REMAIN_CACHE_FALLBACK_TTL_SECONDS = TimeUnit.DAYS.toSeconds(1);
    
    private final RedisCache redisCache;
    private final TicketCategoryMapper ticketCategoryMapper;
    private final ServiceLockTool serviceLockTool;
    private final LocalCacheTicketCategory localCacheTicketCategory;
    private final SingleFlight singleFlight = new SingleFlight();
    
    /**
     * 多级缓存查询票档列表。
     * Caffeine 本地缓存 → Redis → DB，逐级回退。
     *
     * @param programId 节目 ID
     * @param showTime 演出时间（用于计算缓存 TTL）
     * @return 票档 Vo 列表
     */
    public List<TicketCategoryVo> listTicketCategoryByProgramId(Long programId, Date showTime){
        return localCacheTicketCategory.getCache(programId,key -> selectTicketCategoryListByProgramId(programId, 
                CacheTtlUtil.calculateExpireSeconds(showTime), TimeUnit.SECONDS));
    }
    
    /**
     * 按节目 ID 查询票档列表（双检锁防缓存击穿）。
     * Redis 未命中时从 DB 加载并回填，remainNumber 不返回（实时余票由其他接口提供）。
     *
     * @param programId 节目 ID
     * @param expireTime 缓存过期时间
     * @param timeUnit 时间单位
     * @return 票档 Vo 列表
     * @throws TicketFlowFrameException 缓存重建等锁超时（{@code CACHE_LOAD_LOCK_TIMEOUT}）
     */
    public List<TicketCategoryVo> selectTicketCategoryListByProgramId(Long programId,Long expireTime,TimeUnit timeUnit){
        return singleFlight.execute("TICKET_CATEGORY_LIST:" + programId, () -> {
            List<TicketCategoryVo> ticketCategoryVoList = 
                    redisCache.getValueIsList(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_TICKET_CATEGORY_LIST, 
                            programId), TicketCategoryVo.class);
            if (CollectionUtil.isNotEmpty(ticketCategoryVoList)) {
                return ticketCategoryVoList;
            }
            RLock lock = serviceLockTool.getLock(LockType.Reentrant, GET_TICKET_CATEGORY_LOCK,
                    new String[]{String.valueOf(programId)});
            if (!serviceLockTool.tryLock(lock, "GET_TICKET_CATEGORY_LOCK:" + programId)) {
                // 等超时：先再查一次缓存（可能刚好被填好），仍没有就快速失败，不无锁重建
                ticketCategoryVoList = redisCache.getValueIsList(
                        RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_TICKET_CATEGORY_LIST, programId),
                        TicketCategoryVo.class);
                if (CollectionUtil.isNotEmpty(ticketCategoryVoList)) {
                    return ticketCategoryVoList;
                }
                throw new TicketFlowFrameException(BaseCode.CACHE_LOAD_LOCK_TIMEOUT);
            }
            try {
                return redisCache.getValueIsList(
                        RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_TICKET_CATEGORY_LIST, programId),
                        TicketCategoryVo.class,
                        () -> {
                            LambdaQueryWrapper<TicketCategory> ticketCategoryLambdaQueryWrapper =
                                    Wrappers.lambdaQuery(TicketCategory.class).eq(TicketCategory::getProgramId, programId);
                            List<TicketCategory> ticketCategoryList =
                                    ticketCategoryMapper.selectList(ticketCategoryLambdaQueryWrapper);
                            return ticketCategoryList.stream().map(ticketCategory -> {
                                ticketCategory.setRemainNumber(null);
                                TicketCategoryVo ticketCategoryVo = new TicketCategoryVo();
                                BeanUtil.copyProperties(ticketCategory, ticketCategoryVo);
                                return ticketCategoryVo;
                            }).collect(Collectors.toList());
                        }, expireTime, timeUnit);
            } finally {
                if (lock != null && lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        });
    }
    
    /**
     * 查询某个票价档位的余量分布。
     *
     * 读锁（{@code @ServiceLock(Read)}）允许多个线程同时读，写时互斥。
     * 内部双层校验（读锁外一次、手动 ReentrantLock 内二次）：
     *   1) {@code @ServiceLock} 读锁保护 Redis 查询
     *   2) 如果 Redis 未命中，手动加 ReentrantLock 防缓存击穿，
     *      二次检查 Redis 后查 DB 回填
     *
     * Redis 存储结构：Hash，field = ticketCategoryId, value = remainNumber
     * key = PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION:{programId}:{ticketCategoryId}
     * @throws TicketFlowFrameException 缓存重建等锁超时（{@code CACHE_LOAD_LOCK_TIMEOUT}）
     */
    public Map<String, Long> getRedisRemainNumber(Long programId,Long ticketCategoryId){
        return singleFlight.execute("REMAIN_NUMBER:" + programId + ":" + ticketCategoryId, () -> {
            // 第一层：@ServiceLock(Read) 允许并发读，首次 Redis Hash 查询
            Map<String, Long> ticketCategoryRemainNumber =
                    redisCache.getAllMapForHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION,
                            programId,ticketCategoryId), Long.class);
            
            if (CollectionUtil.isNotEmpty(ticketCategoryRemainNumber)) {
                return ticketCategoryRemainNumber;
            }
            // 第二层：手动 ReentrantLock + 二次 Redis 检查（双检锁模式防缓存击穿）
            RLock lock = serviceLockTool.getLock(LockType.Reentrant, GET_REMAIN_NUMBER_LOCK,
                    new String[]{String.valueOf(programId),String.valueOf(ticketCategoryId)});
            if (!serviceLockTool.tryLock(lock, "GET_REMAIN_NUMBER_LOCK:" + programId + ":" + ticketCategoryId)) {
                // 等超时：先再查一次缓存（可能刚好被填好），仍没有就快速失败，不无锁重建
                ticketCategoryRemainNumber =
                        redisCache.getAllMapForHash(RedisKeyBuild.createRedisKey(
                                RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION, programId,ticketCategoryId), Long.class);
                if (CollectionUtil.isNotEmpty(ticketCategoryRemainNumber)) {
                    return ticketCategoryRemainNumber;
                }
                throw new TicketFlowFrameException(BaseCode.CACHE_LOAD_LOCK_TIMEOUT);
            }
            try {
                // 双检：获取锁后再次查询 Redis，防止等待期间其他线程已回填
                ticketCategoryRemainNumber =
                        redisCache.getAllMapForHash(RedisKeyBuild.createRedisKey(
                                RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION, programId,ticketCategoryId), Long.class);
                if (CollectionUtil.isNotEmpty(ticketCategoryRemainNumber)) {
                    return ticketCategoryRemainNumber;
                }
                // 三级回退：从 DB 读取余量并写入 Redis Hash，供后续请求直接命中缓存
                LambdaQueryWrapper<TicketCategory> ticketCategoryLambdaQueryWrapper = Wrappers.lambdaQuery(TicketCategory.class)
                        .eq(TicketCategory::getProgramId, programId).eq(TicketCategory::getId,ticketCategoryId);
                List<TicketCategory> ticketCategoryList = ticketCategoryMapper.selectList(ticketCategoryLambdaQueryWrapper);
                Map<String, Long> map = ticketCategoryList.stream().collect(Collectors.toMap(t -> String.valueOf(t.getId()),
                        TicketCategory::getRemainNumber, (v1, v2) -> v2));
                redisCache.putHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION,
                        programId,ticketCategoryId), map, REMAIN_CACHE_FALLBACK_TTL_SECONDS, TimeUnit.SECONDS);
                return map;
            } finally {
                if (lock != null && lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        });
    }
    
    /**
     * 按节目 + 票档 ID 列表批量查询。
     *
     * @param ticketCategoryDto 票档批量查询参数
     * @return 票档详情 Vo 列表
     */
    public List<TicketCategoryDetailVo> selectList(TicketCategoryListDto ticketCategoryDto) {
        List<TicketCategory> ticketCategorieList = ticketCategoryMapper.selectList(Wrappers.lambdaQuery(TicketCategory.class)
                .eq(TicketCategory::getProgramId, ticketCategoryDto.getProgramId())
                .in(TicketCategory::getId, ticketCategoryDto.getTicketCategoryIdList()));
        return ticketCategorieList.stream().map(ticketCategory -> {
            TicketCategoryDetailVo ticketCategoryDetailVo = new TicketCategoryDetailVo();
            BeanUtil.copyProperties(ticketCategory,ticketCategoryDetailVo);
            return ticketCategoryDetailVo;
        }).collect(Collectors.toList());
    }

}
