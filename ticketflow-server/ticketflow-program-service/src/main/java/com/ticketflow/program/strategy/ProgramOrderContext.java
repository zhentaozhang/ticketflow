package com.ticketflow.program.strategy;

import com.ticketflow.enums.BaseCode;
import lombok.RequiredArgsConstructor;
import com.ticketflow.exception.TicketFlowFrameException;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 订单创建策略上下文（策略模式）。
 * 启动时扫描所有 ProgramOrderStrategy 实现，按 version() 注册到 MAP。
 * 客户端通过 version 参数选择策略；当前生产只开放 V2。
 * <p>
 * 扩展方式：新增 ProgramOrderStrategy 实现并标注 @Component，
 * 自动注入 strategyList，无需修改此文件（满足开闭原则）。
 * <p>
 * 注册表是实例字段而非 static：static Map 会被同 JVM 内多个 Spring 容器
 * （如测试上下文、父子容器）共享，后启动的容器会把前一个的策略覆盖/污染。
 */
@Component
@RequiredArgsConstructor
public class ProgramOrderContext {

    private final Map<String, ProgramOrderStrategy> strategyMap = new HashMap<>(8);

    private final List<ProgramOrderStrategy> programOrderStrategyList;
    /**
     * 启动注册：将所有 ProgramOrderStrategy 实现按 version() 注册到 strategyMap
     */
    @PostConstruct
    public void init() {
        for (ProgramOrderStrategy programOrderStrategy : programOrderStrategyList) {
            strategyMap.put(programOrderStrategy.version(), programOrderStrategy);
        }
    }

    /**
     * 根据版本号获取对应的订单创建策略
     *
     * @param version 策略版本号（如 V1、V2）
     * @return 匹配的订单创建策略
     * @throws TicketFlowFrameException 当版本号不存在时抛出 PROGRAM_ORDER_STRATEGY_NOT_EXIST
     */
    public ProgramOrderStrategy get(String version) {
        return Optional.ofNullable(strategyMap.get(version)).orElseThrow(() ->
                new TicketFlowFrameException(BaseCode.PROGRAM_ORDER_STRATEGY_NOT_EXIST));
    }
}
