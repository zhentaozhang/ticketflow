package com.ticketflow.concurrency;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 进程内并发请求合并器（SingleFlight 模式）。
 * <p>
 * 解决高并发超热点数据下的<b>缓存击穿（Cache Stampede）</b>与<b>锁争抢风暴</b>：
 * 当缓存失效瞬间有多个并发线程请求同一个 key 时，SingleFlight 保证同一时刻只有一个线程真正执行加载逻辑
 * （如查 Redis、争抢分布式锁并回源 DB），其他并发线程共享并等待该次执行结果，直接消除进程内的重复加锁与并发击穿。
 */
public class SingleFlight {

    private static final SingleFlight GLOBAL = new SingleFlight();

    /**
     * 在途合并 key 的数量上限：防止 key 基数无限增长（如恶意/异常 key 风暴）导致 calls map 膨胀。
     * 达到上限后放弃合并、直接执行 loader，牺牲一次合并收益换取内存有界。
     */
    private static final int MAX_IN_FLIGHT_KEYS = 10000;

    /**
     * follower 无超时调用时的兜底等待上限：leader 卡死（loader 永久阻塞 / 线程被杀前未 complete）时，
     * follower 最多等这么久就降级为「自己直接执行 loader」，避免永久阻塞。
     */
    private static final long DEFAULT_FOLLOWER_TIMEOUT_SECONDS = 60L;

    private final ConcurrentHashMap<String, CompletableFuture<Object>> calls = new ConcurrentHashMap<>();

    /**
     * 便捷全局静态调用：合并并发执行。
     *
     * @param key    合并分组标识（如 programId、ticketCategoryId 等）
     * @param loader 数据加载回调
     * @param <T>    返回值类型
     * @return 加载结果
     */
    public static <T> T executeGlobal(String key, Callable<T> loader) {
        return GLOBAL.execute(key, loader);
    }

    /**
     * 便捷全局静态调用：带超时的合并并发执行。
     *
     * @param key     合并分组标识
     * @param timeout 超时时间数值
     * @param unit    时间单位
     * @param loader  数据加载回调
     * @param <T>     返回值类型
     * @return 加载结果
     */
    public static <T> T executeGlobal(String key, long timeout, TimeUnit unit, Callable<T> loader) {
        return GLOBAL.execute(key, timeout, unit, loader);
    }

    /**
     * 合并并发执行。同一个 key 在同一时刻只有一个 caller 执行 loader，其余调用方共享返回值。
     *
     * @param key    合并分组标识
     * @param loader 数据加载回调
     * @param <T>    返回值类型
     * @return 加载结果
     */
    public <T> T execute(String key, Callable<T> loader) {
        return execute(key, 0, null, loader);
    }

    /**
     * 带超时的合并并发执行。
     *
     * @param key     合并分组标识
     * @param timeout 超时时间（&lt;=0 表示无限等待）
     * @param unit    时间单位
     * @param loader  数据加载回调
     * @param <T>     返回值类型
     * @return 加载结果
     * @throws RuntimeException 等待超时、线程被中断或 loader 抛出非运行时异常时包装抛出
     */
    @SuppressWarnings("unchecked")
    public <T> T execute(String key, long timeout, TimeUnit unit, Callable<T> loader) {
        Objects.requireNonNull(key, "SingleFlight key must not be null");
        Objects.requireNonNull(loader, "SingleFlight loader must not be null");

        // 容量保护：在途 key 已满时不再合并，直接执行 loader，避免 calls 无界膨胀。
        // 这是有意的显式降级（而不是超时降级）：key 基数失控时本就不该再合并。
        if (calls.size() >= MAX_IN_FLIGHT_KEYS) {
            try {
                return loader.call();
            } catch (Exception e) {
                throw unwrapOrWrap(e);
            }
        }

        final boolean[] isLeader = new boolean[]{false};
        CompletableFuture<Object> future = calls.computeIfAbsent(key, k -> {
            isLeader[0] = true;
            return new CompletableFuture<>();
        });

        if (isLeader[0]) {
            try {
                T result = loader.call();
                future.complete(result);
                return result;
            } catch (Throwable t) {
                future.completeExceptionally(t);
                throw unwrapOrWrap(t);
            } finally {
                calls.remove(key, future);
            }
        } else {
            try {
                Object result;
                if (timeout > 0 && unit != null) {
                    result = future.get(timeout, unit);
                } else {
                    // 无显式超时也加兜底，防止 leader 永久卡死导致 follower 无限等待。
                    //
                    // 超时后必须明确失败，不能降级为「follower 自己执行 loader」：
                    // leader 一慢，所有 follower 同时转成 leader，一次击穿直接变成 N 次回源 ——
                    // 恰恰是本类存在的目的的反面。超时由调用方决定是否重试
                    // （RedisCacheClient 的回源路径已经有降级处理）。
                    result = future.get(DEFAULT_FOLLOWER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                }
                return (T) result;
            } catch (ExecutionException e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                throw unwrapOrWrap(cause);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("SingleFlight execution interrupted for key: " + key, e);
            } catch (TimeoutException e) {
                throw new RuntimeException("SingleFlight execution timed out for key: " + key, e);
            }
        }
    }

    /**
     * 辅助解包或包装 RuntimeException，保持原始业务异常（如 TicketFlowFrameException）不变
     */
    private static RuntimeException unwrapOrWrap(Throwable t) {
        if (t instanceof RuntimeException) {
            return (RuntimeException) t;
        }
        if (t instanceof Error) {
            throw (Error) t;
        }
        return new RuntimeException(t);
    }
}