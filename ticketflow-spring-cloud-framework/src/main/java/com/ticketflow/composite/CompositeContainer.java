package com.ticketflow.composite;

import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 组合（Composite）模式容器——按 type 分组、按 tier/order 排序后线性执行。
 * <p>
 * 4 条校验链都只有 2~3 个节点，用 tier + order 两个排序维度线性执行即可，
 * 不需要建树 + BFS —— 节点少到树结构省下的比较次数还不如它的构建成本。
 **/
public class CompositeContainer<T> {

    private static final Comparator<AbstractComposite> ORDER = (left, right) -> {
        int tier = Integer.compare(left.executeTier(), right.executeTier());
        return tier != 0 ? tier : Integer.compare(left.executeOrder(), right.executeOrder());
    };

    private final Map<String, List<AbstractComposite>> allCompositeInterfaceMap = new HashMap<>();

    /**
     * 启动时调用：扫描所有 Bean，按 type 分组并排序。
     */
    public void init(ConfigurableApplicationContext applicationContext) {
        Map<String, List<AbstractComposite>> grouped = applicationContext.getBeansOfType(AbstractComposite.class)
                .values()
                .stream()
                .collect(Collectors.groupingBy(AbstractComposite::type));
        grouped.forEach((type, chain) -> chain.sort(ORDER));
        allCompositeInterfaceMap.putAll(grouped);
    }

    /**
     * 运行时调用：按 type 找到校验链，顺序执行。
     */
    public void execute(String type, T param) {
        List<AbstractComposite> chain = Optional.ofNullable(allCompositeInterfaceMap.get(type))
                .orElseThrow(() -> new TicketFlowFrameException(BaseCode.COMPOSITE_NOT_EXIST));
        for (AbstractComposite composite : chain) {
            composite.execute(param);
        }
    }
}