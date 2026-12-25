package com.ticketflow.order.service.statemachine;

import com.ticketflow.enums.OrderStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 状态机只做纯判定，单测覆盖"合法迁移放行、非法迁移拦截"。
 */
class StateMachineTest {

    private final StateMachine stateMachine = new StateMachine();

    @Test
    void 未支付可以支付或取消() {
        assertTrue(stateMachine.canTransit(
                OrderStatus.NO_PAY.getCode(), OrderStatus.PAY.getCode()));
        assertTrue(stateMachine.canTransit(
                OrderStatus.NO_PAY.getCode(), OrderStatus.CANCEL.getCode()));
    }

    @Test
    void 已支付只能进入退款中或直接退单() {
        assertTrue(stateMachine.canTransit(
                OrderStatus.PAY.getCode(), OrderStatus.REFUNDING.getCode()));
        assertTrue(stateMachine.canTransit(
                OrderStatus.PAY.getCode(), OrderStatus.REFUND.getCode()));
        assertFalse(stateMachine.canTransit(
                OrderStatus.PAY.getCode(), OrderStatus.CANCEL.getCode()));
    }

    @Test
    void 退款中可以成功退单或失败回退已支付() {
        assertTrue(stateMachine.canTransit(
                OrderStatus.REFUNDING.getCode(), OrderStatus.REFUND.getCode()));
        assertTrue(stateMachine.canTransit(
                OrderStatus.REFUNDING.getCode(), OrderStatus.PAY.getCode()));
        assertFalse(stateMachine.canTransit(
                OrderStatus.REFUNDING.getCode(), OrderStatus.CANCEL.getCode()));
    }

    @Test
    void 退单是终态() {
        assertFalse(stateMachine.canTransit(OrderStatus.REFUND.getCode(), OrderStatus.PAY.getCode()));
        assertFalse(stateMachine.canTransit(OrderStatus.REFUND.getCode(), OrderStatus.CANCEL.getCode()));
    }

    @Test
    void 非法迁移抛出业务异常() {
        assertThrows(TicketFlowFrameException.class, () -> stateMachine.assertTransit(
                OrderStatus.CANCEL.getCode(), OrderStatus.PAY.getCode()));
        assertDoesNotThrow(() -> stateMachine.assertTransit(
                OrderStatus.NO_PAY.getCode(), OrderStatus.PAY.getCode()));
    }
}
