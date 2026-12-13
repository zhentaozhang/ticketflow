package com.ticketflow.service.statemachine;

import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 订单状态机（T3-4）。
 * <p>
 * 只做一件事：给出 {@code 当前状态 → 目标状态} 是否合法的唯一答案。
 * 数据库 CAS 仍然是最终裁决（并发下两个迁移只能成功一个），本类负责在写库前把非法迁移挡下来，
 * 让"状态不对"以明确业务码失败，而不是写成一条语义错误的数据。
 */
@Component
public class OrderStateMachine {

    private static final Map<Integer, Set<Integer>> ALLOWED_TRANSITIONS = Map.of(
            OrderStatus.NO_PAY.getCode(), Set.of(OrderStatus.PAY.getCode(), OrderStatus.CANCEL.getCode()),
            OrderStatus.PAY.getCode(), Set.of(OrderStatus.REFUNDING.getCode(), OrderStatus.REFUND.getCode()),
            OrderStatus.REFUNDING.getCode(), Set.of(OrderStatus.REFUND.getCode(), OrderStatus.PAY.getCode()),
            OrderStatus.CANCEL.getCode(), Set.of(OrderStatus.REFUND.getCode()),
            OrderStatus.REFUND.getCode(), Set.of()
    );

    public boolean canTransit(Integer from, Integer to) {
        if (from == null || to == null) {
            return false;
        }
        return ALLOWED_TRANSITIONS.getOrDefault(from, Set.of()).contains(to);
    }

    public void assertTransit(Integer from, Integer to) {
        if (!canTransit(from, to)) {
            throw new TicketFlowFrameException(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT.getCode(),
                    "订单状态不允许从 " + OrderStatus.getMsg(from) + " 变更为 " + OrderStatus.getMsg(to));
        }
    }

    /**
     * 允许"原地不动"的迁移断言：CAS 未命中时调用方会走幂等/复查分支，
     * 这里只在状态确实要变化时校验，避免把重复回调误判成非法迁移。
     */
    public void assertTransitOrSame(Integer from, Integer to) {
        if (Objects.equals(from, to)) {
            return;
        }
        assertTransit(from, to);
    }

    /**
     * 一次性判定订单当前状态是否可用于某条业务分支。
     */
    public void assertCurrent(Integer current, OrderStatus expected) {
        if (!Objects.equals(current, expected.getCode())) {
            throw new TicketFlowFrameException(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT.getCode(),
                    "订单当前状态为 " + OrderStatus.getMsg(current) + "，期望 " + expected.getMsg());
        }
    }
}