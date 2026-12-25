package com.ticketflow.program.schedule;

import com.ticketflow.program.service.darkpool.ProgramDarkPoolService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 暗池未命中回流任务：消费延迟 ZSet 中到期的节目票档并刷回公海位图。
 * <p>
 * 暗池撮合脚本在仍有未匹配位时写入 5~15s 随机抖动到期的延迟任务，
 * 这里只处理到期任务，避免全量 SCAN 与整点狙击回流。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DarkPoolFlushTask {

    private final ProgramDarkPoolService programDarkPoolService;

    // 每 5 秒扫一次到期任务，粒度与 5~15s 抖动到期对齐
    @Scheduled(fixedDelay = 5000L)
    public void flush() {
        try {
            int flushed = programDarkPoolService.flushDueDarkPools();
            if (flushed > 0) {
                log.info("暗池延迟回流本轮处理 {} 个节目票档", flushed);
            }
        } catch (Exception e) {
            log.warn("暗池延迟回流任务异常", e);
        }
    }
}
