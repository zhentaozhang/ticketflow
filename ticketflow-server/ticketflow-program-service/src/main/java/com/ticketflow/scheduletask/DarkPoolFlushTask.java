package com.ticketflow.scheduletask;

import com.ticketflow.redis.RedisCache;
import com.ticketflow.service.ProgramDarkPoolService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 暗池未命中抖动回流任务：每 5~15 秒随机间隔把未匹配暗池座位刷回公海位图。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DarkPoolFlushTask {

    private static final Pattern KEY_PATTERN = Pattern.compile(
            ".*d_mai_program_\\{(\\d+)\\}_darkpool_bm_(\\d+)$");

    private final RedisCache redisCache;
    private final ProgramDarkPoolService programDarkPoolService;

    @Scheduled(fixedDelay = 5000L)
    public void flush() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(0L, 10_000L));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        List<String> keys = redisCache.scan("*d_mai_program_*_darkpool_bm_*", 1000);
        if (keys == null || keys.isEmpty()) {
            return;
        }
        for (String key : keys) {
            Matcher matcher = KEY_PATTERN.matcher(key);
            if (!matcher.matches()) {
                continue;
            }
            try {
                Long programId = Long.parseLong(matcher.group(1));
                Long categoryId = Long.parseLong(matcher.group(2));
                List<Integer> flushed = programDarkPoolService.flushDarkPool(programId, categoryId);
                if (!flushed.isEmpty()) {
                    log.info("暗池未命中座位抖动回流 programId : {} categoryId : {} count : {}",
                            programId, categoryId, flushed.size());
                }
            } catch (Exception e) {
                log.warn("暗池座位抖动回流失败 key : {}", key, e);
            }
        }
    }
}
