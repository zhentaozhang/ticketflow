package com.ticketflow.order.messaging.backpressure;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 数据库连接池水位监控器。
 * <p>
 * 适配标准单一数据源与 ShardingSphere 分片数据源，
 * 实时探测各底层 HikariCP 分片连接池的活跃数与排队等待线程数（ThreadsAwaitingConnection），
 * 为 Kafka 异步建单消费端提供动态闭环背压依据，防止 48 线程并行建单打穿数据库连接池。
 */
@Slf4j
@Component
public class DataSourcePoolMonitor {

    /**
     * 触发背压的排队线程数阈值。
     * <p>
     * 原默认 8 太钝：create_order 消费并发 48、而两个分片物理池各 50 连接，
     * 排队到 8 时池子早已打满，压测里 Hikari 以
     * {@code Connection is not available, request timed out after 30005ms} 的形式超时 2600 次，
     * 背压只在 6 个窗口里来得及动作。压到 2：一旦有线程开始排队就让消费端暂停拉取，
     * 把「排队」挡在雪崩之前，而不是等到排长队才反应。
     */
    @Value("${ticketflow.backpressure.awaiting-threads-threshold:2}")
    private volatile int awaitingThreadsThreshold = 2;

    /**
     * 触发背压的连接池饱和度阈值。
     * <p>
     * 原 0.90 意味着 50 个连接要用到 45 个才动作，留给「已经在路上的请求」的余量不足一条 SQL；
     * 0.75 提前介入，仍高于 {@link #recoveryRatioThreshold}（0.45），不会被正常波动来回抖动。
     */
    @Value("${ticketflow.backpressure.saturation-ratio-threshold:0.75}")
    private volatile double saturationRatioThreshold = 0.75;

    /**
     * 解除背压的回落阈值，必须与 {@link #saturationRatioThreshold} 留出足够间隔（回滞带）。
     * <p>
     * 原 0.60 与 0.75 只差 0.15：控制器每 500ms 探一次，池子水位在 0.60~0.75 之间来回摆动时
     * 会连续 pause/resume，消费者反复停启反而比一直暂停更糟。0.45 给出 0.30 的回滞带，
     * 低于它才说明积压确实排空了。
     */
    @Value("${ticketflow.backpressure.recovery-ratio-threshold:0.45}")
    private volatile double recoveryRatioThreshold = 0.45;

    private final List<HikariDataSource> hikariDataSources = Collections.synchronizedList(new ArrayList<>());

    @Autowired(required = false)
    private DataSource dataSource;

    @PostConstruct
    public void init() {
        if (dataSource != null) {
            extractDataSources(dataSource);
        }
    }

    /**
     * 手动注册数据源（供单元测试或动态数据源扩展）
     */
    public void registerDataSource(HikariDataSource ds) {
        if (ds != null && !hikariDataSources.contains(ds)) {
            hikariDataSources.add(ds);
        }
    }

    /**
     * 清空注册的数据源（供测试清理使用）
     */
    public void clearDataSources() {
        hikariDataSources.clear();
    }

    /**
     * 递归或反射提取底层所有 HikariDataSource
     */
    @SuppressWarnings("unchecked")
    private void extractDataSources(DataSource rootDataSource) {
        if (rootDataSource instanceof HikariDataSource) {
            hikariDataSources.add((HikariDataSource) rootDataSource);
            log.info("已注册 HikariDataSource 监控: {}", ((HikariDataSource) rootDataSource).getPoolName());
            return;
        }

        // 尝试从 ShardingSphere 等复合数据源中提取底层 Map<String, DataSource>
        try {
            Method getContextManagerMethod = rootDataSource.getClass().getMethod("getContextManager");
            Object contextManager = getContextManagerMethod.invoke(rootDataSource);
            if (contextManager != null) {
                Method getMetaDataContextsMethod = contextManager.getClass().getMethod("getMetaDataContexts");
                Object metaDataContexts = getMetaDataContextsMethod.invoke(contextManager);
                Method getMetaDataMethod = metaDataContexts.getClass().getMethod("getMetaData");
                Object metaData = getMetaDataMethod.invoke(metaDataContexts);
                Method getDatabasesMethod = metaData.getClass().getMethod("getDatabases");
                Map<String, Object> databases = (Map<String, Object>) getDatabasesMethod.invoke(metaData);

                if (databases != null) {
                    for (Object database : databases.values()) {
                        Method getResourceMetaDataMethod = database.getClass().getMethod("getResourceMetaData");
                        Object resourceMetaData = getResourceMetaDataMethod.invoke(database);
                        Method getDataSourcesMethod = resourceMetaData.getClass().getMethod("getDataSources");
                        Map<String, DataSource> subDataSources = (Map<String, DataSource>) getDataSourcesMethod.invoke(resourceMetaData);
                        if (subDataSources != null) {
                            for (DataSource ds : subDataSources.values()) {
                                if (ds instanceof HikariDataSource && !hikariDataSources.contains(ds)) {
                                    hikariDataSources.add((HikariDataSource) ds);
                                    log.info("从 ShardingSphere 提取并注册底层分片数据源: {}", ((HikariDataSource) ds).getPoolName());
                                }
                            }
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException | ClassCastException e) {
            // 反射链上任一环缺失都会是 NoSuchMethodException / IllegalAccessException / InvocationTargetException，
            // 类型不符则抛 ClassCastException；两种都属于「这个数据源不是可识别的复合结构」，降级即可。
            log.debug("当前数据源非标准复合结构或反射提取未命中，降级保持空监控: {}", e.getMessage());
        }
    }

    /**
     * 判定数据库连接池是否过载（只要有任一分片排队超过上限，或连接池饱和度超过阈值）
     */
    public boolean isOverloaded() {
        if (hikariDataSources.isEmpty()) {
            return false;
        }
        for (HikariDataSource ds : hikariDataSources) {
            HikariPoolMXBean poolBean = ds.getHikariPoolMXBean();
            if (poolBean == null) {
                continue;
            }
            int awaiting = poolBean.getThreadsAwaitingConnection();
            if (awaiting >= awaitingThreadsThreshold) {
                log.warn("[DB_POOL_OVERLOAD] 分片连接池排队严重: pool={}, awaitingThreads={}>={}",
                        ds.getPoolName(), awaiting, awaitingThreadsThreshold);
                return true;
            }
            int active = poolBean.getActiveConnections();
            int max = ds.getMaximumPoolSize();
            if (max > 0 && ((double) active / max) >= saturationRatioThreshold) {
                log.warn("[DB_POOL_OVERLOAD] 分片连接池高负荷饱和: pool={}, active={}, max={}, ratio={}>={}",
                        ds.getPoolName(), active, max, (double) active / max, saturationRatioThreshold);
                return true;
            }
        }
        return false;
    }

    /**
     * 判定数据库连接池是否完全恢复平稳（所有分片无等待排队且活跃率在安全线以下）
     */
    public boolean isRecovered() {
        if (hikariDataSources.isEmpty()) {
            return true;
        }
        for (HikariDataSource ds : hikariDataSources) {
            HikariPoolMXBean poolBean = ds.getHikariPoolMXBean();
            if (poolBean == null) {
                continue;
            }
            if (poolBean.getThreadsAwaitingConnection() > 0) {
                return false;
            }
            int active = poolBean.getActiveConnections();
            int max = ds.getMaximumPoolSize();
            if (max > 0 && ((double) active / max) > recoveryRatioThreshold) {
                return false;
            }
        }
        return true;
    }

    /**
     * 输出各分片连接池状态快照字符串（方便日志打印与排障）
     */
    public String getPoolSummary() {
        if (hikariDataSources.isEmpty()) {
            return "No registered Hikari pools";
        }
        StringBuilder sb = new StringBuilder();
        for (HikariDataSource ds : hikariDataSources) {
            HikariPoolMXBean pool = ds.getHikariPoolMXBean();
            if (pool != null) {
                sb.append(String.format("[%s: active=%d, idle=%d, total=%d, awaiting=%d, max=%d] ",
                        ds.getPoolName(), pool.getActiveConnections(), pool.getIdleConnections(),
                        pool.getTotalConnections(), pool.getThreadsAwaitingConnection(), ds.getMaximumPoolSize()));
            }
        }
        return sb.toString();
    }
}
