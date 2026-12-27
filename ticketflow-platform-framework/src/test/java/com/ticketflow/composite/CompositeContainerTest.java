package com.ticketflow.composite;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 组合校验容器测试：按 tier 再按 order 顺序执行校验链，校验类型不存在时抛异常。
 */
class CompositeContainerTest {

    @Test
    void executeRunsChainOrderedByTierThenOrder() {
        List<String> executionLog = new ArrayList<>();
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("second", TestNode.class, () -> new TestNode("second", 2, 1, executionLog));
        context.registerBean("first", TestNode.class, () -> new TestNode("first", 1, 1, executionLog));
        context.registerBean("third", TestNode.class, () -> new TestNode("third", 2, 2, executionLog));
        context.refresh();

        CompositeContainer<String> container = new CompositeContainer<>();
        container.init(context);
        container.execute("test", "param");
        context.close();

        assertEquals(List.of("first", "second", "third"), executionLog);
    }

    @Test
    void executeThrowsWhenTypeDoesNotExist() {
        CompositeContainer<String> container = new CompositeContainer<>();
        GenericApplicationContext context = new GenericApplicationContext();
        context.refresh();
        container.init(context);
        context.close();

        assertThrows(RuntimeException.class, () -> container.execute("missing", "param"));
    }

    private static final class TestNode extends AbstractComposite<String> {

        private final String name;
        private final int tier;
        private final int order;
        private final List<String> executionLog;

        private TestNode(String name, int tier, int order, List<String> executionLog) {
            this.name = name;
            this.tier = tier;
            this.order = order;
            this.executionLog = executionLog;
        }

        @Override
        protected void execute(String param) {
            executionLog.add(name);
        }

        @Override
        public String type() {
            return "test";
        }

        @Override
        public Integer executeTier() {
            return tier;
        }

        @Override
        public Integer executeOrder() {
            return order;
        }
    }
}