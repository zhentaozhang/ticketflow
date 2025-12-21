package com.ticketflow.bootstrap;

import cn.hutool.core.collection.CollectionUtil;
import cn.hutool.core.util.StrUtil;
import com.ticketflow.base.BusinessThreadPool;
import com.ticketflow.entity.User;
import com.ticketflow.redisson.handler.BloomFilterHandler;
import com.ticketflow.initialize.StartupTask;
import com.ticketflow.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 用户布隆过滤器初始化。启动时将用户ID加载到布隆过滤器，用于用户查询的快速预判。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserBloomFilterInitData implements StartupTask {
    
    private final BloomFilterHandler bloomFilterHandler;
    private final UserService userService;
    
    @Override
    public int order() {
        return 1;
    }
    
    @Override
    public void init() {
        // RBloomFilter 持久化在 Redis，注册/换绑时已实时 add；已存在数据时不做 O(N) 全量重灌。
        if (bloomFilterHandler.count() > 0) {
            log.info("用户 BloomFilter 已存在 {} 条数据，跳过启动全量加载", bloomFilterHandler.count());
            return;
        }
        BusinessThreadPool.execute(() -> {
            // 键集分页逐批加载，避免一次性把整张用户表（含全部字段）读进内存
            int pageSize = UserService.BLOOM_FILTER_PAGE_SIZE;
            Long lastId = null;
            while (true) {
                List<User> userBatch = userService.selectUserBatch(lastId, pageSize);
                if (CollectionUtil.isEmpty(userBatch)) {
                    break;
                }
                for (User user : userBatch) {
                    if (StrUtil.isNotBlank(user.getMobile())) {
                        bloomFilterHandler.add(user.getMobile());
                    }
                }
                lastId = userBatch.get(userBatch.size() - 1).getId();
                if (userBatch.size() < pageSize) {
                    break;
                }
            }
        });
    }
}
