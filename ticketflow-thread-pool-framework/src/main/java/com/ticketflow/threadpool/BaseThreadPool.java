package com.ticketflow.threadpool;

import com.ticketflow.threadlocal.BaseParameterHolder;
import org.slf4j.MDC;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * 父线程 → 子线程的上下文透传工具类。
 * preprocess：保存当前线程的 MDC + BaseParameterHolder，注入父线程上下文
 * postProcess：任务执行完还原，防止线程池复用导致上下文污染
 */
public final class BaseThreadPool {

    private BaseThreadPool() {
    }

    /**
     * 上下文快照：任务执行前保存的子线程 MDC 与 BaseParameterHolder 原始状态
     */
    private record ContextSnapshot(Map<String, String> mdcContext, Map<String, String> holdContext) {
    }

    /**
     * 获取当前线程 MDC 上下文的副本（无上下文返回 null）。
     */
    public static Map<String, String> getContextForTask() {
        return MDC.getCopyOfContextMap();
    }

    /**
     * 获取当前线程 BaseParameterHolder 原始引用（无上下文时为 null）。
     * null 是有意义的状态：preprocess/postProcess 据此决定任务结束后是 removeParameterMap()
     * 还是回填父线程上下文，若返回空 Map 就会把"没有上下文"误判成"空上下文"，
     * 导致复用线程上的脏数据永远不会被清理。
     */
    public static Map<String, String> getContextForHold() {
        // 必须返回副本：原引用会被父子线程共享，而 BaseParameterHolder 内部是普通 HashMap。
        // 子任务里任何 setParameter 都会改到父线程上下文，多 worker 并发写还会在扩容期丢数据。
        Map<String, String> current = BaseParameterHolder.getParameterMap();
        return current == null ? null : new HashMap<>(current);
    }

    /**
     * 包装 Runnable：执行时注入父线程上下文，执行后恢复工作线程原有上下文。
     *
     * @param runnable          原任务，null 返回 null
     * @param parentMdcContext  父线程 MDC 快照（可为 null）
     * @param parentHoldContext 父线程 BaseParameterHolder 快照（可为 null）
     * @return 带上下文透传的任务
     */
    public static Runnable wrapTask(final Runnable runnable, final Map<String, String> parentMdcContext, final Map<String, String> parentHoldContext) {
        if (runnable == null) {
            return null;
        }
        return () -> executeWithContext(() -> {
            runnable.run();
            return null;
        }, parentMdcContext, parentHoldContext);
    }

    /**
     * 包装 Callable：执行时注入父线程上下文，执行后恢复工作线程原有上下文。
     *
     * @param task              原任务，null 返回 null
     * @param parentMdcContext  父线程 MDC 快照（可为 null）
     * @param parentHoldContext 父线程 BaseParameterHolder 快照（可为 null）
     * @param <T>               返回值类型
     * @return 带上下文透传的任务
     */
    public static <T> Callable<T> wrapTask(Callable<T> task, final Map<String, String> parentMdcContext, final Map<String, String> parentHoldContext) {
        if (task == null) {
            return null;
        }
        return () -> executeWithContext(task, parentMdcContext, parentHoldContext);
    }

    private static <T> T executeWithContext(Callable<T> task, Map<String, String> parentMdcContext, Map<String, String> parentHoldContext) {
        ContextSnapshot snapshot = preprocess(parentMdcContext, parentHoldContext);
        try {
            return task.call();
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            postProcess(snapshot);
        }
    }

    /**
     * 切换当前工作线程的上下文，并返回切换前的快照供 {@link #postProcess} 还原。
     * <p>
     * 必须先保存线程原有上下文再覆盖：线程池线程会被复用，
     * 不还原就会把上一个任务的 userId/链路信息泄漏给下一个任务。
     */
    private static ContextSnapshot preprocess(final Map<String, String> parentMdcContext, final Map<String, String> parentHoldContext) {
        Map<String, String> holdContext = BaseParameterHolder.getParameterMap();
        Map<String, String> mdcContext = MDC.getCopyOfContextMap();
        if (parentMdcContext == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(parentMdcContext);
        }
        if (parentHoldContext == null) {
            BaseParameterHolder.removeParameterMap();
        } else {
            BaseParameterHolder.setParameterMap(new HashMap<>(parentHoldContext));
        }
        return new ContextSnapshot(mdcContext, holdContext);
    }

    private static void postProcess(ContextSnapshot snapshot) {
        Map<String, String> mdcContext = snapshot.mdcContext();
        if (mdcContext == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(mdcContext);
        }
        Map<String, String> holdContext = snapshot.holdContext();
        if (holdContext == null) {
            BaseParameterHolder.removeParameterMap();
        } else {
            BaseParameterHolder.setParameterMap(holdContext);
        }
    }
}