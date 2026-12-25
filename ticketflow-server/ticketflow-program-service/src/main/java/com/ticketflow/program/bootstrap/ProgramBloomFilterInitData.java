package com.ticketflow.program.bootstrap;

import cn.hutool.core.collection.CollectionUtil;
import cn.hutool.core.util.StrUtil;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.initialize.StartupTask;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.handler.BloomFilterHandler;
import com.ticketflow.program.service.program.ProgramService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 启动初始化：将所有节目 ID 写入 BloomFilter（@PostConstruct 阶段）。
 * BloomFilter 用于缓存穿透防护——请求查询节目详情时，
 * BloomFilterCheckHandler 先判断 id 是否可能有效。
 * <p>
 * 就绪判据是显式完成标记 {@link RedisKeyManage#PROGRAM_BLOOM_READY}，不是 {@code count() > 0}：
 * 中途失败会留下"非空但不完整"的过滤器，只有一轮全量加载完整走完才写就绪标记。
 * <p>
 * 执行顺序 order=4（在 ProgramCategoryInitData、
 * ProgramElasticsearchInitData 之后）
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProgramBloomFilterInitData implements StartupTask {

    /**
     * 就绪标记保留 30 天而非永久：布隆有容量上限，定期过期重灌一次，避免陈旧过滤器永久驻留。
     */
    private static final long READY_MARK_TTL_DAYS = 30L;

    private final ProgramService programService;
    private final BloomFilterHandler bloomFilterHandler;
    private final RedisCache redisCache;

    /**
     * 执行优先级
     *
     * @return 4（在所有数据初始化完成之后最后执行）
     */
    @Override
    public int order() {
        return 4;
    }

    /**
     * 将所有节目 ID 写入 BloomFilter，用于缓存穿透防护
     */
    @Override
    public void init() {
        if (isReady()) {
            log.info("节目 BloomFilter 已完成全量加载（就绪标记存在），跳过启动重灌，当前约 {} 条",
                    bloomFilterHandler.count());
            return;
        }
        List<Long> allProgramIdList = programService.getAllProgramIdList();
        if (CollectionUtil.isNotEmpty(allProgramIdList)) {
            allProgramIdList.forEach(programId -> bloomFilterHandler.add(String.valueOf(programId)));
        }
        markReady();
        log.info("节目 BloomFilter 全量加载完成，本次写入 {} 条",
                allProgramIdList == null ? 0 : allProgramIdList.size());
    }

    private boolean isReady() {
        try {
            String mark = redisCache.get(
                    RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_BLOOM_READY), String.class);
            return StrUtil.isNotBlank(mark);
        } catch (Exception e) {
            log.warn("读取节目 BloomFilter 就绪标记失败，按未就绪处理", e);
            return false;
        }
    }

    private void markReady() {
        try {
            redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_BLOOM_READY), "1",
                    READY_MARK_TTL_DAYS, TimeUnit.DAYS);
        } catch (Exception e) {
            log.warn("写入节目 BloomFilter 就绪标记失败（不影响本次已加载的数据）", e);
        }
    }
}
