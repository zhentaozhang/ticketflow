package com.ticketflow.order.service;

import com.ticketflow.order.service.order.OrderCompensationService;
import com.ticketflow.order.service.order.OrderReconciliationService;

import com.ticketflow.order.entity.OrderProgram;
import com.ticketflow.order.mapper.OrderProgramMapper;
import com.ticketflow.order.mapper.OrderTicketUserRecordMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 对账游标测试。
 * <p>
 * 批次游标必须跨轮持久化：不能每轮都 selectNoHandleBatch(programId, 0L, 200)，
 * 否则只要前 200 行里有一条毒数据（票档被删、RPC 持续失败），该节目的对账就永久停摆，
 * 后面的行永远轮不到，PROGRAM_RECORD 会一直长。
 */
@ExtendWith(MockitoExtension.class)
class OrderReconciliationServiceCursorTest {

    private static final Long PROGRAM_ID = 6001L;

    @Mock
    private RedisCache redisCache;

    @Mock
    private OrderTicketUserRecordMapper orderTicketUserRecordMapper;

    @Mock
    private OrderProgramMapper orderProgramMapper;

    @Mock
    private com.ticketflow.order.service.handler.OrderProgramRecordHandler orderProgramRecordHandler;

    @Mock
    private com.ticketflow.order.service.handler.SeatHandler seatHandler;

    @Mock
    private com.ticketflow.order.service.handler.TicketRemainNumberHandler ticketRemainNumberHandler;

    @Mock
    private OrderCompensationService compensationService;

    @Mock
    private com.ticketflow.contract.client.ProgramClient programClient;

    @InjectMocks
    private OrderReconciliationService orderTaskService;

    @Test
    void 第二轮从上一轮结束位置继续_不再重复扫前200行() {
        when(redisCache.get(any(RedisKeyBuild.class), eq(String.class))).thenReturn("500");
        when(orderProgramMapper.selectNoHandleBatch(eq(PROGRAM_ID), eq(500L), anyInt()))
                .thenReturn(List.of(orderProgram(501L), orderProgram(502L)));
        // 本批订单没有待对账流水：直接收敛，不进入补偿分支
        when(orderTicketUserRecordMapper.selectList(any())).thenReturn(List.of());

        orderTaskService.reconciliationTask(PROGRAM_ID);

        verify(orderProgramMapper).selectNoHandleBatch(PROGRAM_ID, 500L, 200);
        // 游标推进到本批最后一行，下一轮从这里继续
        verify(redisCache).set(any(RedisKeyBuild.class), eq("502"), anyLong(), any());
    }

    @Test
    void 扫到末尾时回到0重新开始() {
        when(redisCache.get(any(RedisKeyBuild.class), eq(String.class))).thenReturn("900");
        when(orderProgramMapper.selectNoHandleBatch(eq(PROGRAM_ID), eq(900L), anyInt()))
                .thenReturn(List.of());
        when(orderProgramMapper.selectNoHandleBatch(eq(PROGRAM_ID), eq(0L), anyInt()))
                .thenReturn(List.of(orderProgram(1L)));

        orderTaskService.reconciliationTask(PROGRAM_ID);

        // 回绕后确实从 0 重新扫了一遍，而不是就此认定「没有待对账数据」
        verify(orderProgramMapper).selectNoHandleBatch(PROGRAM_ID, 0L, 200);
    }

    private OrderProgram orderProgram(Long id) {
        OrderProgram orderProgram = new OrderProgram();
        orderProgram.setId(id);
        orderProgram.setProgramId(PROGRAM_ID);
        orderProgram.setOrderNumber(id + 100000L);
        return orderProgram;
    }
}
