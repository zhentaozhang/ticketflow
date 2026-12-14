package com.ticketflow.trace;

import com.ticketflow.threadlocal.BaseParameterHolder;
import io.opentelemetry.context.Scope;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;

import java.util.HashMap;
import java.util.Map;

/**
 * 链路与参数上下文句柄。
 * <p>
 * 支持 try-with-resources 语法，在关闭时恢复或清理线程池工作线程的 MDC、ThreadLocal 及 OTel Scope，
 * 杜绝线程池复用导致的串号污染。
 * <p>
 * 两个快照字段都在构造时拷贝一份自己的副本：调用方传进来的 Map 之后可能继续被修改
 * （MDC.getCopyOfContextMap() 的返回值本身就是可变副本），
 * 若直接持有引用，close() 时还原的就不是"进入作用域那一刻"的状态。
 * 副本保持可变——close() 会把它回填进 BaseParameterHolder，
 * 后续 setParameter() 还要在这张 Map 上继续写。
 */
@Slf4j
public class TraceContextHandle implements AutoCloseable {

    private final Scope otelScope;
    private final Map<String, String> previousMdc;
    private final Map<String, String> previousHold;

    public TraceContextHandle(Scope otelScope, Map<String, String> previousMdc, Map<String, String> previousHold) {
        this.otelScope = otelScope;
        this.previousMdc = copyOrNull(previousMdc);
        this.previousHold = copyOrNull(previousHold);
    }

    private static Map<String, String> copyOrNull(Map<String, String> source) {
        return source == null ? null : new HashMap<>(source);
    }

    @Override
    public void close() {
        // OTel Scope 关闭失败不能连带跳过上下文还原：MDC/ThreadLocal 若留在复用线程上，
        // 下一个请求就会读到上一个请求的身份。null 快照表示进入作用域前本来就没有上下文，
        // 此时必须清除而不是跳过，否则旧值会继续粘在线程上。
        try {
            if (otelScope != null) {
                otelScope.close();
            }
        } catch (Exception e) {
            log.warn("关闭 OTel Scope 异常", e);
        } finally {
            if (previousMdc == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(previousMdc);
            }

            if (previousHold == null) {
                BaseParameterHolder.removeParameterMap();
            } else {
                BaseParameterHolder.setParameterMap(previousHold);
            }
        }
    }
}
