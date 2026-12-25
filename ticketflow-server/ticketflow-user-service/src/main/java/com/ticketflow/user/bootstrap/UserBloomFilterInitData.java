package com.ticketflow.user.bootstrap;

import cn.hutool.core.collection.CollectionUtil;
import cn.hutool.core.util.StrUtil;
import com.ticketflow.threadpool.BusinessThreadPool;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.user.entity.User;
import com.ticketflow.initialize.StartupTask;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.handler.BloomFilterHandler;
import com.ticketflow.user.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 用户布隆过滤器初始化。启动时将已存在的用户手机号加载到布隆过滤器，用于注册判重的快速预判。
 * <p>
 * <b>就绪判据是显式完成标记，不是 {@code count() > 0}</b>：
 * 初始化是"逐批读库 + 逐条 add"的长过程，中途失败（重启、库超时）会留下一个"非空但不完整"的
 * 过滤器。如果拿 {@code count() > 0} 当就绪判据，此后每次启动都会跳过重灌，
 * 那部分用户就被永久漏掉了——布隆的假阴性会让人"注册成功但账号重复"，
 * 而误判率随时间劣化且没有任何信号。
 * <p>
 * 流程：只有一轮全量加载<b>完整走完</b>才写 {@code USER_BLOOM_READY}；
 * 下次启动读不到标记就重新灌一遍（重复 add 是幂等的，不会放大位图）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserBloomFilterInitData implements StartupTask {

    /**
     * 就绪标记的保留时长。
     * <p>
     * 不设永久：布隆本身有容量上限（expectedInsertions），长期运行后需要有一次重新评估的机会；
     * 标记过期后下一轮启动会重灌一遍，代价是一次全表分页扫描，换来的是"不会被一份陈旧过滤器永久污染"。
     */
    private static final long READY_MARK_TTL_DAYS = 30L;

    private final BloomFilterHandler bloomFilterHandler;
    private final UserService userService;
    private final RedisCache redisCache;

    @Override
    public int order() {
        return 1;
    }

    @Override
    public void init() {
        if (isReady()) {
            log.info("用户 BloomFilter 已完成全量加载（就绪标记存在），跳过启动重灌，当前约 {} 条",
                    bloomFilterHandler.count());
            return;
        }
        // 异步加载：启动阶段不读整张用户表，避免拖长就绪时间。
        // 只有整轮跑完才 markReady；中途进程退出则不会留下标记，下次启动整轮重灌（重复 add 幂等）。
        BusinessThreadPool.execute(() -> {
            try {
                // 键集分页逐批加载，避免一次性把整张用户表（含全部字段）读进内存
                int pageSize = UserService.BLOOM_FILTER_PAGE_SIZE;
                Long lastId = null;
                int loaded = 0;
                while (true) {
                    List<User> userBatch = userService.selectUserBatch(lastId, pageSize);
                    if (CollectionUtil.isEmpty(userBatch)) {
                        break;
                    }
                    for (User user : userBatch) {
                        if (StrUtil.isNotBlank(user.getMobile())) {
                            bloomFilterHandler.add(user.getMobile());
                            loaded++;
                        }
                    }
                    lastId = userBatch.get(userBatch.size() - 1).getId();
                    if (userBatch.size() < pageSize) {
                        break;
                    }
                }
                markReady();
                log.info("用户 BloomFilter 全量加载完成，本次写入 {} 条", loaded);
            } catch (Exception e) {
                // 不写就绪标记：下一轮启动会重新灌一遍。
                // 这里刻意不重试——启动任务重试会把启动窗口拖长，而重灌一次的成本远低于此。
                log.error("用户 BloomFilter 全量加载失败，本次不写就绪标记（下次启动重试）", e);
            }
        });
    }

    private boolean isReady() {
        try {
            String mark = redisCache.get(
                    RedisKeyBuild.createRedisKey(RedisKeyManage.USER_BLOOM_READY), String.class);
            return StrUtil.isNotBlank(mark);
        } catch (Exception e) {
            // 读不到标记（Redis 抖动）按"未就绪"处理：宁可多灌一遍，也不要带着不完整的过滤器跑
            log.warn("读取 BloomFilter 就绪标记失败，按未就绪处理", e);
            return false;
        }
    }

    private void markReady() {
        try {
            redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.USER_BLOOM_READY), "1",
                    READY_MARK_TTL_DAYS, TimeUnit.DAYS);
        } catch (Exception e) {
            log.warn("写入 BloomFilter 就绪标记失败（不影响本次已加载的数据）", e);
        }
    }
}
