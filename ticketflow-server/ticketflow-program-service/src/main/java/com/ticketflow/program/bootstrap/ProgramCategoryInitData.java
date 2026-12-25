package com.ticketflow.program.bootstrap;

import com.ticketflow.threadpool.BusinessThreadPool;
import lombok.RequiredArgsConstructor;
import com.ticketflow.initialize.StartupTask;
import com.ticketflow.program.service.program.ProgramCategoryService;
import org.springframework.stereotype.Component;

/**
 * 启动初始化：加载节目分类数据到 Redis（@PostConstruct 阶段）。
 * 通过 ProgramCategoryService.programCategoryRedisDataInit() 将分类列表写入
 * Redis Hash，供节目查询页使用。
 * <p>
 * 执行顺序 order=1（最早执行）
 */
@Component
@RequiredArgsConstructor
public class ProgramCategoryInitData implements StartupTask {

    private final ProgramCategoryService programCategoryService;

    /**
     * 执行优先级
     *
     * @return 1（最先执行）
     */
    @Override
    public int order() {
        return 1;
    }

    /**
     * 异步加载节目分类数据到 Redis
     */
    @Override
    public void init() {
        BusinessThreadPool.execute(() -> {
            programCategoryService.programCategoryRedisDataInit();
        });
    }
}
