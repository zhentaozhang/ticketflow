package com.ticketflow.order.service;

import com.ticketflow.order.service.payment.PaidRefundSettleService;
import com.ticketflow.order.service.refund.OrderRefundApplyService;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ticketflow.contract.client.PayClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderRefundApply;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderRefundApplyMapper;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.order.service.enums.RefundApplyStatus;
import com.ticketflow.order.service.idempotent.IdempotentExecutor;
import com.ticketflow.order.service.statemachine.OrderStateMachine;
import com.ticketflow.idgenerator.UidGenerator;
import com.ticketflow.contract.vo.RefundStatusVo;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 退票确认的锁边界守卫：渠道查询必须在锁外，状态落库必须在锁内。
 * <p>
 * 这条约束的代价很具体：确认任务是每分钟批量跑的，一次渠道抖动就能让订单锁排队排满，
 * 把支付回调、取消、其它实例的确认全部堵在后面——而锁超时只会表现成"操作太频繁"，
 * 看不出根因在"锁里有个几百毫秒的远程调用"。
 */
@ExtendWith(MockitoExtension.class)
class OrderRefundApplyServiceLockScopeTest {

    private static final Long APPLY_NO = 3001L;
    private static final Long ORDER_NUMBER = 4001L;

    @Mock
    private OrderMapper orderMapper;

    @Mock
    private OrderRefundApplyMapper orderRefundApplyMapper;

    @Mock
    private PayClient payClient;

    @Mock
    private PaidRefundSettleService paidRefundSettleService;

    @Mock
    private OrderStateMachine orderStateMachine;

    @Mock
    private TransactionTemplate transactionTemplate;

    @Mock
    private IdempotentExecutor idempotentExecutor;

    @Mock
    private UidGenerator uidGenerator;

    @Mock
    private ServiceLockTool serviceLockTool;

    private OrderRefundApplyService service;

    private final AtomicBoolean lockHeld = new AtomicBoolean(false);

    /**
     * LambdaQueryWrapper 依赖 MyBatis-Plus 的 lambda 元数据缓存，纯单测里没有容器初始化它。
     * 不注册的话，{@code Wrappers.lambdaQuery(...)} 会抛 "can not find lambda cache"。
     */
    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Order.class);
        TableInfoHelper.initTableInfo(assistant, OrderRefundApply.class);
    }

    @BeforeEach
    void setUp() throws Exception {
        service = new OrderRefundApplyService(orderMapper, orderRefundApplyMapper, payClient,
                paidRefundSettleService, orderStateMachine, transactionTemplate, idempotentExecutor,
                new SimpleMeterRegistry(), uidGenerator, serviceLockTool);
        RLock lock = mock(RLock.class);
        lenient().when(serviceLockTool.getLock(any(LockType.class), anyString(), any(String[].class)))
                .thenReturn(lock);
        lenient().when(lock.tryLock(anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
            lockHeld.set(true);
            return true;
        });
        lenient().when(lock.isHeldByCurrentThread()).thenReturn(true);
        lenient().doAnswer(invocation -> {
            lockHeld.set(false);
            return null;
        }).when(lock).unlock();
        // 幂等执行器在确认路径上只做限速包装：单测里让它直通，否则 driveRefund 永远不执行
        lenient().when(idempotentExecutor.runOnce(anyString(), anyString(), anyLong(), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    invocation.<Runnable>getArgument(3).run();
                    return true;
                });
    }

    @Test
    @DisplayName("渠道状态查询发生在订单锁之外")
    void refundStatusQueryHappensOutsideLock() {
        givenRefunding();
        when(payClient.refundStatus(any())).thenAnswer(invocation -> {
            assertFalse(lockHeld.get(), "渠道查询发生时订单锁已被持有——锁内远程调用又回来了");
            return ApiResponse.ok(refundStatus(2));
        });
        when(paidRefundSettleService.settlePaidRefund(any())).thenReturn(true);

        service.confirm(ORDER_NUMBER, APPLY_NO);

        verify(paidRefundSettleService).settlePaidRefund(any());
    }

    @Test
    @DisplayName("渠道退款驱动（driveRefund）发生在订单锁之外")
    void driveRefundHappensOutsideLock() {
        givenRefunding();
        // -1 = 渠道侧没有退款单，需要重新驱动
        when(payClient.refundStatus(any())).thenReturn(ApiResponse.ok(refundStatus(-1)));
        when(payClient.refund(any())).thenAnswer(invocation -> {
            assertFalse(lockHeld.get(), "渠道退款发生时订单锁已被持有");
            return ApiResponse.ok("ok");
        });

        service.confirm(ORDER_NUMBER, APPLY_NO);

        verify(payClient).refund(any());
    }

    @Test
    @DisplayName("渠道处理中时不加锁、不改状态")
    void processingStatusDoesNothing() {
        givenRefunding();
        when(payClient.refundStatus(any())).thenReturn(ApiResponse.ok(refundStatus(1)));

        service.confirm(ORDER_NUMBER, APPLY_NO);

        verify(serviceLockTool, never()).getLock(any(), anyString(), any());
        verify(paidRefundSettleService, never()).settlePaidRefund(any());
    }

    @Test
    @DisplayName("锁内重读发现已不是退款中：不再落状态（渠道那几百毫秒里被推进了）")
    void rereadInsideLockSkipsWhenAlreadyAdvanced() {
        // 第一次读：退款中；锁内重读：已退单
        when(orderRefundApplyMapper.selectOne(any())).thenReturn(refundingApply());
        when(orderMapper.selectOne(any()))
                .thenReturn(order(OrderStatus.REFUNDING.getCode()))
                .thenReturn(order(OrderStatus.REFUND.getCode()));
        when(payClient.refundStatus(any())).thenReturn(ApiResponse.ok(refundStatus(2)));

        service.confirm(ORDER_NUMBER, APPLY_NO);

        verify(paidRefundSettleService, never()).settlePaidRefund(any());
    }

    @Test
    @DisplayName("渠道确认退款成功后，申请单在锁内被标记成功")
    void markSuccessInsideLock() {
        givenRefunding();
        when(payClient.refundStatus(any())).thenReturn(ApiResponse.ok(refundStatus(2)));
        when(paidRefundSettleService.settlePaidRefund(any())).thenReturn(true);
        when(orderRefundApplyMapper.update(any(), any())).thenAnswer(invocation -> {
            assertEquals(true, lockHeld.get(), "申请单收尾必须在锁内");
            return 1;
        });

        service.confirm(ORDER_NUMBER, APPLY_NO);

        verify(orderRefundApplyMapper).update(any(), any());
    }

    // ==================== 辅助 ====================

    private void givenRefunding() {
        when(orderRefundApplyMapper.selectOne(any())).thenReturn(refundingApply());
        when(orderMapper.selectOne(any())).thenReturn(order(OrderStatus.REFUNDING.getCode()));
    }

    private OrderRefundApply refundingApply() {
        OrderRefundApply apply = new OrderRefundApply();
        apply.setApplyNo(APPLY_NO);
        apply.setOrderNumber(ORDER_NUMBER);
        apply.setApplyStatus(RefundApplyStatus.REFUNDING.getCode());
        apply.setRefundAmount(new java.math.BigDecimal("100.00"));
        return apply;
    }

    private Order order(Integer status) {
        Order order = new Order();
        order.setOrderNumber(ORDER_NUMBER);
        order.setOrderStatus(status);
        order.setUserId(1L);
        order.setProgramId(10L);
        order.setOrderPrice(new java.math.BigDecimal("100.00"));
        order.setPayOrderType(PayChannel.ALIPAY.getCode());
        return order;
    }

    private RefundStatusVo refundStatus(int status) {
        RefundStatusVo vo = new RefundStatusVo();
        vo.setRefundStatus(status);
        return vo;
    }
}
