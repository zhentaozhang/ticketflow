package com.ticketflow.bootstrap;


import cn.hutool.core.collection.CollectionUtil;
import com.ticketflow.redisson.handler.BloomFilterHandler;
import com.ticketflow.initialize.StartupTask;
import com.ticketflow.service.ProgramService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 启动初始化：将所有节目 ID 写入 BloomFilter（@PostConstruct 阶段）。
 * BloomFilter 用于缓存穿透防护——请求查询节目详情时，
 * ProgramBloomFilterCheckHandler 先判断 id 是否可能有效。
 *
 * 执行顺序 order=4（在 ProgramCategoryInitData、
 * ProgramElasticsearchInitData 之后）
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProgramBloomFilterInit implements StartupTask {
    
    private final ProgramService programService;
    private final BloomFilterHandler bloomFilterHandler;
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
        if (bloomFilterHandler.count() > 0) {
            log.info("节目 BloomFilter 已存在 {} 条数据，跳过启动全量加载", bloomFilterHandler.count());
            return;
        }
        List<Long> allProgramIdList = programService.getAllProgramIdList();
        if (CollectionUtil.isEmpty(allProgramIdList)) {
            return;
        }
        allProgramIdList.forEach(programId -> bloomFilterHandler.add(String.valueOf(programId)));
    }
}
