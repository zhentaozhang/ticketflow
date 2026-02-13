package com.ticketflow.strategy.impl;

import com.ticketflow.dto.ProgramOrderCreateDto;
import com.ticketflow.enums.CompositeCheckType;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.composite.CompositeContainer;
import com.ticketflow.service.ProgramOrderService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V1 下单策略的编排测试。
 * <p>
 * V1 是刻意保留的降级路径（前端有「禁止自动回落 V1」的约定，但手工切回 V1 必须可用），
 * 它没有自己的业务逻辑，只有两件事要守住：
 * <ol>
 *   <li>先跑组合校验，再落单——校验失败必须一条订单都不产生；</li>
 *   <li>落单时带的是 V1 版本号，不能串到 V2 的异步链路上去。</li>
 * </ol>
 * 锁与防重由 {@code @ServiceLock} / {@code @RepeatExecuteLimit} 的切面负责，
 * 单测里直接调真实方法即可（注解不生效正是我们想隔离的部分）。
 */
@ExtendWith(MockitoExtension.class)
class ProgramOrderV1StrategyTest {

    @Mock
    private ProgramOrderService programOrderService;

    @Mock
    private CompositeContainer compositeContainer;

    @InjectMocks
    private ProgramOrderV1Strategy programOrderV1Strategy;

    private static final String ORDER_NUMBER = "1001";
    private static final Integer V1_VERSION = ProgramOrderVersion.V1_VERSION.getValue();

    @Test
    void 先执行组合校验再同步落单() {
        ProgramOrderCreateDto dto = new ProgramOrderCreateDto();
        when(programOrderService.createNew(dto, V1_VERSION)).thenReturn(ORDER_NUMBER);

        String orderNumber = programOrderV1Strategy.createOrder(dto);

        assertEquals(ORDER_NUMBER, orderNumber);
        InOrder inOrder = inOrder(compositeContainer, programOrderService);
        inOrder.verify(compositeContainer)
                .execute(CompositeCheckType.PROGRAM_ORDER_CREATE_CHECK.getValue(), dto);
        inOrder.verify(programOrderService).createNew(dto, V1_VERSION);
    }

    @Test
    void 组合校验失败时不落单() {
        ProgramOrderCreateDto dto = new ProgramOrderCreateDto();
        RuntimeException checkFailure = new RuntimeException("重复下单");
        org.mockito.Mockito.doThrow(checkFailure)
                .when(compositeContainer)
                .execute(anyString(), any());

        RuntimeException thrown = org.junit.jupiter.api.Assertions.assertThrows(
                RuntimeException.class, () -> programOrderV1Strategy.createOrder(dto));

        assertEquals(checkFailure, thrown);
        verify(programOrderService, never()).createNew(any(), any());
    }

    @Test
    void 版本号固定为V1() {
        assertEquals("v1", programOrderV1Strategy.version());
    }
}
