package com.ticketflow.order.service;

import com.ticketflow.order.service.order.OrderCreateService;
import com.ticketflow.order.service.order.OrderLifecycleService;
import com.ticketflow.order.service.order.OrderProgramCacheReverseService;
import com.ticketflow.order.service.order.OrderProgramSyncService;
import com.ticketflow.order.service.order.OrderQueryService;
import com.ticketflow.order.service.order.OrderService;
import com.ticketflow.order.service.order.OrderTicketUserRecordService;
import com.ticketflow.order.service.order.OrderTicketUserService;
import com.ticketflow.order.service.order.PostCommitWorkDispatcher;
import com.ticketflow.order.service.payment.OrderPaymentService;
import com.ticketflow.order.service.refund.OrderRefundService;
import com.ticketflow.order.service.ticket.TicketService;

import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ticketflow.idgenerator.UidGenerator;
import com.ticketflow.contract.client.PayClient;
import com.ticketflow.contract.client.ProgramClient;
import com.ticketflow.contract.client.UserClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.constant.Constant;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.contract.dto.OrderCreateCommand;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.order.service.domain.ProgramSyncPayload;
import com.ticketflow.contract.dto.*;
import com.ticketflow.order.dto.OrderCancelDto;
import com.ticketflow.order.dto.OrderGetDto;
import com.ticketflow.order.dto.OrderListDto;
import com.ticketflow.order.dto.OrderPayCheckDto;
import com.ticketflow.order.dto.OrderPayDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderProgram;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.order.entity.OrderTicketUserAggregate;
import com.ticketflow.order.entity.OrderTicketUserRecord;
import com.ticketflow.enums.*;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderProgramMapper;
import com.ticketflow.order.mapper.OrderProgramSyncMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.request.CustomizeRequestWrapper;
import com.ticketflow.order.config.OrderProperties;
import com.ticketflow.threadlocal.BaseParameterHolder;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.contract.vo.*;
import com.ticketflow.order.vo.OrderGetVo;
import com.ticketflow.order.vo.OrderListVo;
import com.ticketflow.order.vo.OrderPayCheckVo;
import jakarta.servlet.http.HttpServletRequest;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.redisson.api.RLock;
import org.springframework.beans.BeanUtils;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.ticketflow.constant.Constant.ALIPAY_NOTIFY_FAILURE_RESULT;
import static com.ticketflow.constant.Constant.ALIPAY_NOTIFY_SUCCESS_RESULT;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * OrderService 核心订单生命周期测试：
 * 创建（doCreate/create/createByMq）、支付（pay/getPayDto）、支付检查（payCheck）、
 * 取消（cancel/initiateCancel）、状态流转（updateOrderRelatedData/checkOrderStatus）、
 * 座位缓存操作（syncProgramCache）、异步回调（alipayNotify）、
 * MQ 创建（createMq）、查询（get/selectList/simpleList/accountOrderCount/getCache）。
 *
 * 说明：
 * 1. 自引用 orderService 字段注入 mock，用于验证 payCheck/alipayNotify 中
 *    orderService.updateOrderRelatedData 的调用；cancel/initiateCancel 走真实链路。
 * 2. SpringUtil 静态容器需 @BeforeAll 初始化（createRedisKey 依赖前缀）。
 */
class OrderServiceTest {

    private OrderService orderService;
    private OrderLifecycleService orderLifecycleServiceMock;
    private UidGenerator uidGenerator;
    private OrderMapper orderMapper;
    private OrderTicketUserMapper orderTicketUserMapper;
    private OrderTicketUserService orderTicketUserService;
    private OrderTicketUserRecordService orderTicketUserRecordService;
    private OrderProgramCacheReverseService orderProgramCacheReverseService;
    private RedisCache redisCache;
    private PayClient payClient;
    private UserClient userClient;
    private OrderProperties orderProperties;
    private ServiceLockTool serviceLockTool;
    private ProgramClient programClient;
    private OrderProgramMapper orderProgramMapper;
    private OrderProgramSyncMapper orderProgramSyncMapper;
    private OrderProgramSyncService orderProgramSyncService;
    private OrderRefundService orderRefundService;
    private RLock lock;

    private static final Long ORDER_NUMBER = 1001L;
    private static final Long USER_ID = 1L;
    private static final Long PROGRAM_ID = 10L;
    private static final Long IDENTIFIER_ID = 99L;
    private static final Long TICKET_CATEGORY_ID = 200L;
    private static final Long SEAT_ID = 3000L;
    private static final Long TICKET_USER_ID = 4000L;

    @BeforeAll
    static void initSpringUtil() {
        ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
        when(context.getEnvironment()).thenReturn(mock(ConfigurableEnvironment.class));
        new SpringUtil().initialize(context);
    }

    @AfterAll
    static void clearSpringUtil() {
        new SpringUtil().initialize(null);
    }

    @BeforeEach
    void setUp() throws Exception {
        orderLifecycleServiceMock = mock(OrderLifecycleService.class);
        uidGenerator = mock(UidGenerator.class);
        orderMapper = mock(OrderMapper.class);
        orderTicketUserMapper = mock(OrderTicketUserMapper.class);
        orderTicketUserService = mock(OrderTicketUserService.class);
        orderTicketUserRecordService = mock(OrderTicketUserRecordService.class);
        orderProgramCacheReverseService = mock(OrderProgramCacheReverseService.class);
        redisCache = mock(RedisCache.class);
        payClient = mock(PayClient.class);
        userClient = mock(UserClient.class);
        orderProperties = new OrderProperties();
        ReflectionTestUtils.setField(orderProperties, "orderPayNotifyUrl", "http://pay/order/alipay/notify");
        ReflectionTestUtils.setField(orderProperties, "orderPayReturnUrl", "http://front/paySuccess");
        serviceLockTool = mock(ServiceLockTool.class);
        programClient = mock(ProgramClient.class);
        orderProgramMapper = mock(OrderProgramMapper.class);
        orderProgramSyncMapper = mock(OrderProgramSyncMapper.class);
        orderProgramSyncService = mock(OrderProgramSyncService.class);
        orderRefundService = mock(OrderRefundService.class);
        // 关闭退款默认成功（= 渠道已确认到账且本地已收尾）：退款细节由 OrderRefundServiceTest 覆盖，
        // 本类只验证「编排是否把退款交给它、视图是否跟随结果」
        when(orderRefundService.refundClosedOrder(anyString(), any(BigDecimal.class), anyString())).thenReturn(true);
        // createMq 用 TransactionTemplate 显式圈建单事务；单测里直接执行回调，等价于无事务语义
        TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
        when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        });
        lock = mock(RLock.class);
        when(serviceLockTool.getLock(any(), anyString(), any())).thenReturn(lock);
        // 回调里的订单锁是带等待上限的 tryLock：默认拿得到锁，走正常处理链路
        when(lock.tryLock(anyLong(), any(TimeUnit.class))).thenReturn(true);

        OrderQueryService orderQueryService =
                new OrderQueryService(orderMapper, orderTicketUserMapper, userClient);
        com.ticketflow.order.service.statemachine.OrderStateMachine orderStateMachine =
                new com.ticketflow.order.service.statemachine.OrderStateMachine();
        MeterRegistry meterRegistry = mock(MeterRegistry.class);
        TicketService ticketService = mock(TicketService.class);
        OrderLifecycleService orderLifecycleService = new OrderLifecycleService(
                uidGenerator,
                orderMapper,
                orderTicketUserMapper,
                orderTicketUserRecordService,
                orderProgramCacheReverseService,
                orderProgramSyncMapper,
                orderProgramSyncService,
                ticketService,
                redisCache,
                orderQueryService,
                orderStateMachine,
                // 提交后动作同步执行：断言不必等线程池，也不会因为异步而偶发失败。
                // 两种派发语义在测试里都退化为直接执行——测试关心的是"有没有被派发"，
                // 池满时的差异（guaranteed 同步 / best-effort 丢弃）由 AsyncPostCommitWorkDispatcher 自己保证。
                new PostCommitWorkDispatcher() {
                    @Override
                    public void dispatchGuaranteed(Runnable work) {
                        work.run();
                    }

                    @Override
                    public void dispatchBestEffort(Runnable work) {
                        work.run();
                    }
                });
        OrderCreateService orderCreateService = new OrderCreateService(
                uidGenerator,
                orderMapper,
                orderTicketUserService,
                orderTicketUserRecordService,
                orderProgramMapper,
                programClient,
                redisCache,
                transactionTemplate);
        OrderPaymentService orderPaymentService = new OrderPaymentService(
                orderMapper,
                orderQueryService,
                orderLifecycleServiceMock,
                orderRefundService,
                payClient,
                orderProperties,
                serviceLockTool,
                meterRegistry);
        orderService = new OrderService(
                orderQueryService,
                orderCreateService,
                orderPaymentService,
                orderLifecycleService,
                orderProgramCacheReverseService,
                redisCache);
    }


    // ==================== 创建 doCreate/create/createByMq ====================

    private OrderCreateCommand buildCreateDomain() {
        OrderCreateCommand domain = new OrderCreateCommand();
        domain.setIdentifierId(IDENTIFIER_ID);
        domain.setOrderNumber(ORDER_NUMBER);
        domain.setProgramId(PROGRAM_ID);
        domain.setProgramItemPicture("pic");
        domain.setUserId(USER_ID);
        domain.setProgramTitle("节目");
        domain.setProgramPlace("场馆");
        domain.setOrderPrice(new BigDecimal("100.00"));
        domain.setOrderVersion(ProgramOrderVersion.V2_VERSION.getValue());
        OrderTicketUserCreateDto ticketUserCreateDto = new OrderTicketUserCreateDto();
        ticketUserCreateDto.setSeatId(SEAT_ID);
        ticketUserCreateDto.setTicketCategoryId(TICKET_CATEGORY_ID);
        ticketUserCreateDto.setTicketUserId(TICKET_USER_ID);
        ticketUserCreateDto.setOrderPrice(new BigDecimal("100.00"));
        domain.setOrderTicketUserCreateDtoList(List.of(ticketUserCreateDto));
        return domain;
    }

    @Test
    void doCreate订单已存在时抛ORDER_EXIST() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(new Order());
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.doCreate(buildCreateDomain()));
        assertEquals(BaseCode.ORDER_EXIST.getCode(), e.getCode());
    }

    @Test
    void doCreate正常创建时插入四张表且不碰限购计数() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        when(uidGenerator.getUid()).thenReturn(1L, 2L, 3L);
        String orderNumber = orderService.doCreate(buildCreateDomain());
        assertEquals(String.valueOf(ORDER_NUMBER), orderNumber);

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(orderCaptor.capture());
        assertEquals(ORDER_NUMBER, orderCaptor.getValue().getOrderNumber());
        assertEquals(PROGRAM_ID, orderCaptor.getValue().getProgramId());
        assertEquals("电子票", orderCaptor.getValue().getDistributionMode());

        ArgumentCaptor<List<OrderTicketUser>> ticketUserCaptor = ArgumentCaptor.forClass(List.class);
        verify(orderTicketUserService).saveBatch(ticketUserCaptor.capture());
        assertEquals(1, ticketUserCaptor.getValue().size());
        assertEquals(SEAT_ID, ticketUserCaptor.getValue().get(0).getSeatId());

        ArgumentCaptor<List<OrderTicketUserRecord>> recordCaptor = ArgumentCaptor.forClass(List.class);
        verify(orderTicketUserRecordService).saveBatch(recordCaptor.capture());
        assertEquals(1, recordCaptor.getValue().size());
        assertEquals(RecordType.REDUCE.getCode(), recordCaptor.getValue().get(0).getRecordTypeCode());
        assertEquals(IDENTIFIER_ID, recordCaptor.getValue().get(0).getIdentifierId());

        ArgumentCaptor<OrderProgram> orderProgramCaptor = ArgumentCaptor.forClass(OrderProgram.class);
        verify(orderProgramMapper).insert(orderProgramCaptor.capture());
        assertEquals(ORDER_NUMBER, orderProgramCaptor.getValue().getOrderNumber());

        // 单账号限购计数由 program-service 的 Lua 脚本原子维护，建单侧一条 Redis 脚本都不能发，
        // 否则限购额度会被双倍扣减
        verify(redisCache, never()).executeScript(any(RedisScript.class), anyList(), any());
    }

    @Test
    void create_成功落库不重复递增限购() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        when(uidGenerator.getUid()).thenReturn(1L, 2L, 3L);
        OrderCreateMq mq = new OrderCreateMq();
        BeanUtils.copyProperties(buildCreateDomain(), mq);
        String orderNumber = orderService.createByMq(mq);
        assertEquals(String.valueOf(ORDER_NUMBER), orderNumber);
        verify(redisCache, never()).executeScript(any(RedisScript.class), anyList(), any());
    }

    // ==================== 支付 pay ====================

    private Order buildOrder(Integer orderStatus) {
        Order order = new Order();
        order.setId(1L);
        order.setOrderNumber(ORDER_NUMBER);
        order.setUserId(USER_ID);
        order.setProgramId(PROGRAM_ID);
        order.setIdentifierId(IDENTIFIER_ID);
        order.setOrderPrice(new BigDecimal("100.00"));
        order.setOrderStatus(orderStatus);
        order.setOrderVersion(ProgramOrderVersion.V2_VERSION.getValue());
        return order;
    }

    private OrderPayDto buildPayDto(String channel) {
        OrderPayDto orderPayDto = new OrderPayDto();
        orderPayDto.setOrderNumber(ORDER_NUMBER);
        orderPayDto.setChannel(channel);
        orderPayDto.setPrice(new BigDecimal("100.00"));
        return orderPayDto;
    }

    /** 渠道侧确认这笔账单已支付（payCheck 的 tradeCheck 成功响应）。 */
    private TradeCheckVo paidTradeCheckVo() {
        TradeCheckVo tradeCheckVo = new TradeCheckVo();
        tradeCheckVo.setSuccess(true);
        tradeCheckVo.setPayBillStatus(PayBillStatus.PAY.getCode());
        return tradeCheckVo;
    }

    @Test
    void pay订单不存在时抛ORDER_NOT_EXIST() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.pay(buildPayDto(PayChannel.ALIPAY.getValue())));
        assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
    }

    @Test
    void pay订单已取消时抛ORDER_CANCEL() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.CANCEL.getCode()));
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.pay(buildPayDto(PayChannel.ALIPAY.getValue())));
        assertEquals(BaseCode.ORDER_CANCEL.getCode(), e.getCode());
    }

    @Test
    void pay订单已支付时抛ORDER_PAY() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.PAY.getCode()));
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.pay(buildPayDto(PayChannel.ALIPAY.getValue())));
        assertEquals(BaseCode.ORDER_PAY.getCode(), e.getCode());
    }

    @Test
    void pay订单已退款时抛ORDER_REFUND() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.REFUND.getCode()));
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.pay(buildPayDto(PayChannel.ALIPAY.getValue())));
        assertEquals(BaseCode.ORDER_REFUND.getCode(), e.getCode());
    }

    @Test
    void pay订单不属于当前登录用户时按订单不存在处理() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        BaseParameterHolder.setParameter(Constant.USER_ID, String.valueOf(USER_ID + 1));
        try {
            TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                    () -> orderService.pay(buildPayDto(PayChannel.ALIPAY.getValue())));
            assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
            verify(payClient, never()).commonPay(any(PayDto.class));
        } finally {
            BaseParameterHolder.removeParameter(Constant.USER_ID);
        }
    }

    @Test
    void pay归属校验早于状态判断不泄露他人订单状态() {
        // 别人的已取消订单：必须报「订单不存在」，不能报 ORDER_CANCEL
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.CANCEL.getCode()));
        BaseParameterHolder.setParameter(Constant.USER_ID, String.valueOf(USER_ID + 1));
        try {
            TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                    () -> orderService.pay(buildPayDto(PayChannel.ALIPAY.getValue())));
            assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
        } finally {
            BaseParameterHolder.removeParameter(Constant.USER_ID);
        }
    }

    @Test
    void pay金额与订单金额不一致时抛PAY_PRICE_NOT_EQUAL_ORDER_PRICE() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        OrderPayDto orderPayDto = buildPayDto(PayChannel.ALIPAY.getValue());
        orderPayDto.setPrice(new BigDecimal("99.00"));
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.pay(orderPayDto));
        assertEquals(BaseCode.PAY_PRICE_NOT_EQUAL_ORDER_PRICE.getCode(), e.getCode());
    }

    @Test
    void pay支付宝渠道时使用支付宝回调地址并返回支付跳转地址() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        when(payClient.commonPay(any(PayDto.class))).thenReturn(ApiResponse.ok("https://alipay/pay"));
        String result = orderService.pay(buildPayDto(PayChannel.ALIPAY.getValue()));
        assertEquals("https://alipay/pay", result);
        ArgumentCaptor<PayDto> payDtoCaptor = ArgumentCaptor.forClass(PayDto.class);
        verify(payClient).commonPay(payDtoCaptor.capture());
        assertEquals(orderProperties.getOrderPayNotifyUrl(), payDtoCaptor.getValue().getNotifyUrl());
        assertEquals(String.valueOf(ORDER_NUMBER), payDtoCaptor.getValue().getOrderNumber());
    }

    @Test
    void pay支付服务返回失败时抛异常携带支付服务响应码() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        ApiResponse<String> failResponse = ApiResponse.error(9999, "支付失败");
        when(payClient.commonPay(any(PayDto.class))).thenReturn(failResponse);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.pay(buildPayDto(PayChannel.ALIPAY.getValue())));
        assertEquals(9999, e.getCode());
    }

    // ==================== 支付检查 payCheck ====================

    private OrderPayCheckDto buildPayCheckDto(Integer payChannelType) {
        OrderPayCheckDto orderPayCheckDto = new OrderPayCheckDto();
        orderPayCheckDto.setOrderNumber(ORDER_NUMBER);
        orderPayCheckDto.setPayChannelType(payChannelType);
        return orderPayCheckDto;
    }

    @Test
    void payCheck订单不存在时抛ORDER_NOT_EXIST() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode())));
        assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
    }

    @Test
    void payCheck订单不属于当前登录用户时按订单不存在处理且不查渠道() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        BaseParameterHolder.setParameter(Constant.USER_ID, String.valueOf(USER_ID + 1));
        try {
            TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                    () -> orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode())));
            assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
            verify(payClient, never()).tradeCheck(any(TradeCheckDto.class));
        } finally {
            BaseParameterHolder.removeParameter(Constant.USER_ID);
        }
    }

    @Test
    void payCheck他人已取消订单不触发退款() {
        // 别人的已取消订单：既不能返回订单详情，也不能按这个单号向渠道发起退款
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.CANCEL.getCode()));
        BaseParameterHolder.setParameter(Constant.USER_ID, String.valueOf(USER_ID + 1));
        try {
            TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                    () -> orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode())));
            assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
            verify(orderRefundService, never()).refundClosedOrder(anyString(), any(BigDecimal.class), anyString());
        } finally {
            BaseParameterHolder.removeParameter(Constant.USER_ID);
        }
    }

    @Test
    void payCheck取消订单且支付渠道非法时抛PAY_CHANNEL_NOT_EXIST() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.CANCEL.getCode()));
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.payCheck(buildPayCheckDto(999)));
        assertEquals(BaseCode.PAY_CHANNEL_NOT_EXIST.getCode(), e.getCode());
    }

    @Test
    void payCheck取消订单且退款成功时视图置为退款状态() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.CANCEL.getCode()));
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(paidTradeCheckVo()));
        when(orderRefundService.refundClosedOrder(anyString(), any(BigDecimal.class), anyString())).thenReturn(true);

        OrderPayCheckVo vo = orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode()));

        // 退款细节（幂等键、到账确认、本地收尾）在 OrderRefundService 内，这里只验证编排与视图
        assertEquals(OrderStatus.REFUND.getCode(), vo.getOrderStatus());
        assertNotNull(vo.getRefundOrderTime());
        verify(orderRefundService).refundClosedOrder(String.valueOf(ORDER_NUMBER), new BigDecimal("100.00"),
                PayChannel.ALIPAY.getValue());
        verify(orderMapper, never()).update(any(Order.class), any(Wrapper.class));
    }

    @Test
    void payCheck取消订单但退款未确认到账时视图保持取消状态() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.CANCEL.getCode()));
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(paidTradeCheckVo()));
        // 钱可能已经退出去了，也可能没有：视图必须保持已取消，让下一次轮询继续尝试
        when(orderRefundService.refundClosedOrder(anyString(), any(BigDecimal.class), anyString())).thenReturn(false);

        OrderPayCheckVo vo = orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode()));

        assertEquals(OrderStatus.CANCEL.getCode(), vo.getOrderStatus());
        assertNull(vo.getRefundOrderTime());
        verify(orderRefundService).refundClosedOrder(anyString(), any(BigDecimal.class), anyString());
    }

    @Test
    void payCheck取消订单且渠道未收款时不发起退款() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.CANCEL.getCode()));
        TradeCheckVo tradeCheckVo = new TradeCheckVo();
        tradeCheckVo.setSuccess(true);
        tradeCheckVo.setPayBillStatus(PayBillStatus.NO_PAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo));

        OrderPayCheckVo vo = orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode()));

        // 抢票场景里绝大多数被取消的订单都没付过钱，不能“盲退”
        assertEquals(OrderStatus.CANCEL.getCode(), vo.getOrderStatus());
        verify(orderRefundService, never()).refundClosedOrder(anyString(), any(BigDecimal.class), anyString());
        verify(orderMapper, never()).update(any(Order.class), any(Wrapper.class));
    }

    @Test
    void payCheck对账服务返回失败时抛异常() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.error(8888, "对账失败"));
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode())));
        assertEquals(8888, e.getCode());
    }

    @Test
    void payCheck对账结果为空时抛PAY_BILL_NOT_EXIST() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(null));
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode())));
        assertEquals(BaseCode.PAY_BILL_NOT_EXIST.getCode(), e.getCode());
    }

    @Test
    void payCheck对账未成功时抛PAY_TRADE_CHECK_ERROR() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        TradeCheckVo tradeCheckVo = new TradeCheckVo();
        tradeCheckVo.setSuccess(false);
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo));
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode())));
        assertEquals(BaseCode.PAY_TRADE_CHECK_ERROR.getCode(), e.getCode());
    }

    @Test
    void payCheck账单已支付且本地状态未支付时调用状态流转更新() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        TradeCheckVo tradeCheckVo = new TradeCheckVo();
        tradeCheckVo.setSuccess(true);
        tradeCheckVo.setPayBillStatus(PayBillStatus.PAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo));
        OrderPayCheckVo vo = orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode()));
        // VO.orderStatus 是**订单**状态，断言必须用 OrderStatus。
        // PayBillStatus 与 OrderStatus 是两套独立枚举，码值相同不代表语义一致。
        assertEquals(OrderStatus.PAY.getCode(), vo.getOrderStatus());
        assertNotNull(vo.getPayOrderTime());
        verify(orderLifecycleServiceMock).updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY);
    }

    @Test
    void payCheck账单状态与本地一致时不触发状态流转() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.PAY.getCode()));
        TradeCheckVo tradeCheckVo = new TradeCheckVo();
        tradeCheckVo.setSuccess(true);
        tradeCheckVo.setPayBillStatus(PayBillStatus.PAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo));
        orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode()));
        verify(orderLifecycleServiceMock, never()).updateOrderRelatedData(any(), any());
    }

    @Test
    void payCheck状态落库失败时抛ORDER_STATUS_UPDATE_ERROR而不是报已支付() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        TradeCheckVo tradeCheckVo = new TradeCheckVo();
        tradeCheckVo.setSuccess(true);
        tradeCheckVo.setPayBillStatus(PayBillStatus.PAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo));
        // 钱已经到渠道，本地事务却写失败：这里必须如实报错。
        // 返回「已支付」会让前端显示购票成功，而订单随后会被关单任务取消并退款。
        doThrow(new RuntimeException("数据库写入失败")).when(orderLifecycleServiceMock)
                .updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode())));
        assertEquals(BaseCode.ORDER_STATUS_UPDATE_ERROR.getCode(), e.getCode());
        verify(orderLifecycleServiceMock).updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY);
    }

    @Test
    void payCheck状态落库失败时保留原业务异常码() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        TradeCheckVo tradeCheckVo = new TradeCheckVo();
        tradeCheckVo.setSuccess(true);
        tradeCheckVo.setPayBillStatus(PayBillStatus.PAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo));
        doThrow(new TicketFlowFrameException(BaseCode.ORDER_CANCEL_ERROR)).when(orderLifecycleServiceMock)
                .updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode())));
        assertEquals(BaseCode.ORDER_CANCEL_ERROR.getCode(), e.getCode());
    }

    @Test
    void payCheck状态已被并发变更时按数据库最新状态回显() {
        Order paidOrder = buildOrder(OrderStatus.PAY.getCode());
        paidOrder.setPayOrderTime(new Date(1700000000000L));
        when(orderMapper.selectOne(any(Wrapper.class)))
                .thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()), paidOrder);
        TradeCheckVo tradeCheckVo = new TradeCheckVo();
        tradeCheckVo.setSuccess(true);
        tradeCheckVo.setPayBillStatus(PayBillStatus.PAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo));
        doThrow(new TicketFlowFrameException(BaseCode.ORDER_STATUS_CHANGED)).when(orderLifecycleServiceMock)
                .updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY);
        OrderPayCheckVo vo = orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode()));
        // 并发仲裁不算失败：视图按数据库真实状态回显，且不能凭空捏造支付时间
        assertEquals(OrderStatus.PAY.getCode(), vo.getOrderStatus());
        assertEquals(new Date(1700000000000L), vo.getPayOrderTime());
        verify(orderRefundService, never()).refundClosedOrder(anyString(), any(BigDecimal.class), anyString());
    }

    @Test
    void payCheck渠道已收款但订单已被取消时发起退款() {
        Order cancelledOrder = buildOrder(OrderStatus.CANCEL.getCode());
        when(orderMapper.selectOne(any(Wrapper.class)))
                .thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()), cancelledOrder);
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(paidTradeCheckVo()));
        doThrow(new TicketFlowFrameException(BaseCode.ORDER_STATUS_CHANGED)).when(orderLifecycleServiceMock)
                .updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY);

        OrderPayCheckVo vo = orderService.payCheck(buildPayCheckDto(PayChannel.ALIPAY.getCode()));

        // 钱到了、票没给：按支付回调同一套收尾逻辑立刻退款，不必等对账任务
        verify(orderRefundService).refundClosedOrder(String.valueOf(ORDER_NUMBER), new BigDecimal("100.00"),
                PayChannel.ALIPAY.getValue());
        assertEquals(OrderStatus.CANCEL.getCode(), vo.getOrderStatus());
    }

    // ==================== 状态流转 updateOrderRelatedData ====================

    private List<OrderTicketUser> buildOrderTicketUserList() {
        OrderTicketUser orderTicketUser = new OrderTicketUser();
        orderTicketUser.setId(1L);
        orderTicketUser.setOrderNumber(ORDER_NUMBER);
        orderTicketUser.setTicketCategoryId(TICKET_CATEGORY_ID);
        orderTicketUser.setSeatId(SEAT_ID);
        orderTicketUser.setTicketUserId(TICKET_USER_ID);
        orderTicketUser.setOrderPrice(new BigDecimal("100.00"));
        orderTicketUser.setOrderStatus(OrderStatus.NO_PAY.getCode());
        return List.of(orderTicketUser);
    }

    private void stubUpdateOrderRelatedDataCommon(Integer orderStatus) {
        stubUpdateOrderRelatedDataCommon(orderStatus, ProgramOrderVersion.V2_VERSION.getValue());
    }

    private void stubUpdateOrderRelatedDataCommon(Integer orderStatus, Integer orderVersion) {
        Order order = buildOrder(orderStatus);
        order.setOrderVersion(orderVersion);
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(order);
        when(orderTicketUserMapper.selectList(any(Wrapper.class))).thenReturn(buildOrderTicketUserList());
        when(uidGenerator.getUid()).thenReturn(9L);
        when(orderMapper.update(any(Order.class), any(Wrapper.class))).thenReturn(1);
        when(orderTicketUserMapper.update(any(OrderTicketUser.class), any(Wrapper.class))).thenReturn(1);
        when(redisCache.getForHash(any(), anyString(), any())).thenReturn(new SeatVo());
    }

    @Test
    void updateOrderRelatedData非法状态时抛OPERATE_ORDER_STATUS_NOT_PERMIT() {
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.NO_PAY));
        assertEquals(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT.getCode(), e.getCode());
    }

    @Test
    void updateOrderRelatedData订单不存在时抛ORDER_NOT_EXIST() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.CANCEL));
        assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
    }

    @Test
    void updateOrderRelatedData订单已取消时抛ORDER_CANCEL() {
        stubUpdateOrderRelatedDataCommon(OrderStatus.CANCEL.getCode());
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY));
        assertEquals(BaseCode.ORDER_CANCEL.getCode(), e.getCode());
    }

    @Test
    void updateOrderRelatedData订单已支付时抛ORDER_PAY() {
        stubUpdateOrderRelatedDataCommon(OrderStatus.PAY.getCode());
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.CANCEL));
        assertEquals(BaseCode.ORDER_PAY.getCode(), e.getCode());
    }

    @Test
    void updateOrderRelatedData订单已退款时抛ORDER_REFUND() {
        stubUpdateOrderRelatedDataCommon(OrderStatus.REFUND.getCode());
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.CANCEL));
        assertEquals(BaseCode.ORDER_REFUND.getCode(), e.getCode());
    }

    @Test
    void updateOrderRelatedData购票人订单为空时抛TICKET_USER_ORDER_NOT_EXIST() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        when(orderTicketUserMapper.selectList(any(Wrapper.class))).thenReturn(new ArrayList<>());
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.CANCEL));
        assertEquals(BaseCode.TICKET_USER_ORDER_NOT_EXIST.getCode(), e.getCode());
    }

    @Test
    void updateOrderRelatedData取消时写入增加记录并扣减账户订单数() {
        stubUpdateOrderRelatedDataCommon(OrderStatus.NO_PAY.getCode(), ProgramOrderVersion.V1_VERSION.getValue());
        orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.CANCEL);

        ArgumentCaptor<Order> updateOrderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).update(updateOrderCaptor.capture(), any(Wrapper.class));
        assertEquals(OrderStatus.CANCEL.getCode(), updateOrderCaptor.getValue().getOrderStatus());
        assertNotNull(updateOrderCaptor.getValue().getCancelOrderTime());

        ArgumentCaptor<List<OrderTicketUserRecord>> recordCaptor = ArgumentCaptor.forClass(List.class);
        verify(orderTicketUserRecordService).saveBatch(recordCaptor.capture());
        OrderTicketUserRecord record = recordCaptor.getValue().get(0);
        assertEquals(RecordType.INCREASE.getCode(), record.getRecordTypeCode());
        assertEquals(IDENTIFIER_ID, record.getIdentifierId());
        assertEquals(TICKET_USER_ID, record.getTicketUserId());

        // 限购计数回退与座位/余票收敛都交给了 OrderProgramCacheReverseService（细节见其单测），
        // 这里只验证「编排在取消分支把两件事都交出去了、并且没绕过去直接调节目服务」
        verify(orderProgramCacheReverseService).safeRollbackAccountOrderCount(USER_ID, PROGRAM_ID, 1);
        verify(orderProgramCacheReverseService).syncProgramCache(eq(PROGRAM_ID), eq(ORDER_NUMBER), anyMap(),
                eq(OrderStatus.CANCEL), eq(IDENTIFIER_ID), eq(USER_ID), anyList());
        verify(programClient, never()).operateProgramData(any());
        // V1 也走 outbox：延迟消息只有一次机会，失败会让节目 DB 永久停在旧状态
        verify(orderProgramSyncMapper).enqueue(eq(ORDER_NUMBER), any(), anyString());
        verify(orderProgramSyncService).flushAfterCommit(any());
    }

    @Test
    void updateOrderRelatedData支付时登记节目数据同步并在提交后推送() {
        stubUpdateOrderRelatedDataCommon(OrderStatus.NO_PAY.getCode());
        when(programClient.operateProgramData(any(ProgramOperateDataDto.class))).thenReturn(ApiResponse.ok(true));
        orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY);

        ArgumentCaptor<Order> updateOrderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).update(updateOrderCaptor.capture(), any(Wrapper.class));
        assertEquals(OrderStatus.PAY.getCode(), updateOrderCaptor.getValue().getOrderStatus());
        assertNotNull(updateOrderCaptor.getValue().getPayOrderTime());

        ArgumentCaptor<List<OrderTicketUserRecord>> recordCaptor = ArgumentCaptor.forClass(List.class);
        verify(orderTicketUserRecordService).saveBatch(recordCaptor.capture());
        assertEquals(RecordType.CHANGE_STATUS.getCode(), recordCaptor.getValue().get(0).getRecordTypeCode());

        verify(redisCache, never()).executeScript(any(RedisScript.class), anyList(), any());

        // 入队在事务内：状态 CAS 与"留下待同步记录"要么同时成立，要么都不成立
        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(orderProgramSyncMapper).enqueue(eq(ORDER_NUMBER), any(), payloadCaptor.capture());
        ProgramSyncPayload enqueuedPayload = JSON.parseObject(payloadCaptor.getValue(), ProgramSyncPayload.class);
        assertEquals(PROGRAM_ID, enqueuedPayload.getProgramId());
        assertEquals(ORDER_NUMBER, enqueuedPayload.getOrderNumber());
        assertEquals(IDENTIFIER_ID, enqueuedPayload.getIdentifierId());
        assertEquals(SellStatus.SOLD.getCode(), enqueuedPayload.getSellStatus());
        assertEquals(List.of(SEAT_ID), enqueuedPayload.getTicketCategorySeatMap().get(TICKET_CATEGORY_ID));

        // 真正的 Feign 收敛交给提交后的 outbox 执行端，OrderService 不直接调节目服务
        ArgumentCaptor<ProgramSyncPayload> flushCaptor = ArgumentCaptor.forClass(ProgramSyncPayload.class);
        verify(orderProgramSyncService).flushAfterCommit(flushCaptor.capture());
        assertEquals(ORDER_NUMBER, flushCaptor.getValue().getOrderNumber());
        verify(orderProgramCacheReverseService).syncProgramCache(eq(PROGRAM_ID), eq(ORDER_NUMBER), anyMap(),
                eq(OrderStatus.PAY), eq(IDENTIFIER_ID), eq(USER_ID), anyList());
        verify(programClient, never()).operateProgramData(any());
    }

    @Test
    void updateOrderRelatedData支付时节目数据同步抛异常不影响已提交状态() {
        stubUpdateOrderRelatedDataCommon(OrderStatus.NO_PAY.getCode());
        // 事务已提交后的同步失败：不能回滚订单，也不能把异常抛给调用方（否则支付回调会以为失败并重试）
        doThrow(new RuntimeException("节目服务异常")).when(orderProgramSyncService).flushAfterCommit(any());

        assertDoesNotThrow(() -> orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY));

        ArgumentCaptor<Order> updateOrderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).update(updateOrderCaptor.capture(), any(Wrapper.class));
        assertEquals(OrderStatus.PAY.getCode(), updateOrderCaptor.getValue().getOrderStatus());
        verify(orderProgramCacheReverseService).syncProgramCache(eq(PROGRAM_ID), eq(ORDER_NUMBER), anyMap(),
                eq(OrderStatus.PAY), eq(IDENTIFIER_ID), eq(USER_ID), anyList());
    }

    @Test
    void updateOrderRelatedDataV1支付时同样登记outbox() {
        stubUpdateOrderRelatedDataCommon(OrderStatus.NO_PAY.getCode(), ProgramOrderVersion.V1_VERSION.getValue());

        orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY);

        // V1 与 V2 共用 outbox：DB 收敛不依赖一次性延迟消息
        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(orderProgramSyncMapper).enqueue(eq(ORDER_NUMBER), any(), payloadCaptor.capture());
        ProgramSyncPayload enqueuedPayload = JSON.parseObject(payloadCaptor.getValue(), ProgramSyncPayload.class);
        assertEquals(SellStatus.SOLD.getCode(), enqueuedPayload.getSellStatus());
        verify(orderProgramSyncService).flushAfterCommit(any());
        verify(orderProgramCacheReverseService).syncProgramCache(eq(PROGRAM_ID), eq(ORDER_NUMBER), anyMap(),
                eq(OrderStatus.PAY), eq(IDENTIFIER_ID), eq(USER_ID), anyList());
        verify(programClient, never()).operateProgramData(any());
    }

    @Test
    void updateOrderRelatedData同步器激活时数据同步延迟到事务提交后() {
        stubUpdateOrderRelatedDataCommon(OrderStatus.NO_PAY.getCode());
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.initSynchronization();
        try {
            orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.CANCEL);
            // 同步器激活：Lua 脚本不应立即执行，而是注册到 afterCommit 回调（事务提交后）
            verify(redisCache, never()).executeScript(any(RedisScript.class), anyList(), any());
            verify(orderProgramCacheReverseService, never()).syncProgramCache(any(), any(), anyMap(),
                    any(), any(), any(), anyList());
            verify(orderProgramCacheReverseService, never()).safeRollbackAccountOrderCount(any(), any(), anyInt());
            // 节目数据同步也只在事务提交后才推进，不能在状态还没落库时就去推 DB
            verify(orderProgramSyncService, never()).flushAfterCommit(any());
            // 但入队必须在事务内完成，否则提交后崩溃会丢掉同步任务
            verify(orderProgramSyncMapper).enqueue(eq(ORDER_NUMBER), any(), anyString());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void updateOrderRelatedData主订单条件更新未命中时抛ORDER_STATUS_CHANGED() {
        stubUpdateOrderRelatedDataCommon(OrderStatus.NO_PAY.getCode());
        // 影响行数为 0 = CAS 未命中：状态已被另一条流程改掉（并发仲裁输了），属于正常结果不是故障
        when(orderMapper.update(any(Order.class), any(Wrapper.class))).thenReturn(0);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.CANCEL));
        assertEquals(BaseCode.ORDER_STATUS_CHANGED.getCode(), e.getCode());
    }

    @Test
    void updateOrderRelatedData主订单更新带前置状态条件() {
        // Lambda 条件在生成 SQL 时才解析列名，纯单测需要先初始化 MP 的 TableInfo 缓存
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        stubUpdateOrderRelatedDataCommon(OrderStatus.NO_PAY.getCode());
        orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.CANCEL);

        ArgumentCaptor<Wrapper<Order>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(orderMapper).update(any(Order.class), wrapperCaptor.capture());
        String sqlSegment = wrapperCaptor.getValue().getSqlSegment();
        // 条件更新：WHERE 需要同时带订单号（定位）和前置状态（CAS 期望值）
        assertTrue(sqlSegment.contains("order_number"), sqlSegment);
        assertTrue(sqlSegment.contains("order_status"), sqlSegment);
    }

    @Test
    void updateOrderRelatedData更新购票人订单失败时抛ORDER_CANCEL_ERROR() {
        stubUpdateOrderRelatedDataCommon(OrderStatus.NO_PAY.getCode());
        when(orderTicketUserMapper.update(any(OrderTicketUser.class), any(Wrapper.class))).thenReturn(0);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.updateOrderRelatedData(ORDER_NUMBER, OrderStatus.CANCEL));
        assertEquals(BaseCode.ORDER_CANCEL_ERROR.getCode(), e.getCode());
    }

    // ==================== 并发竞态：支付 / 取消同时到达 ====================

    /**
     * 真并发测试：两个线程同时走“支付”和“取消”，它们都先读到“未支付”，然后再去执行条件更新（CAS）。
     * <p>
     * 这里用一个共享状态模拟“数据库那一行上的条件更新”语义：
     * 只有当前还是“未支付”的才改得动（影响行数 1），后到的拿到 0 行。
     * <p>
     * 它要证明的是：<b>即使锁完全不起作用（这里直接调方法，根本没有锁），
     * 也只有一个赢家能完成迁移，而输家一步资源动作都不会做。</b>
     * MySQL 行锁那一半是数据库的契约（要真库的 IT 才能端到端证明），
     * 这里验证的是应用层不会把“两个都当赢家”。
     */
    @Test
    void 支付和取消同时到达时只有一个能完成状态迁移() throws Exception {
        AtomicReference<Integer> statusInDb = new AtomicReference<>(OrderStatus.NO_PAY.getCode());
        CyclicBarrier bothRead = new CyclicBarrier(2);
        when(orderMapper.selectOne(any(Wrapper.class))).thenAnswer(invocation -> {
            Integer current = statusInDb.get();
            Order snapshot = buildOrder(current);
            if (Objects.equals(current, OrderStatus.NO_PAY.getCode())) {
                // 把“读到当前状态”这一瞬间对齐：两个线程都拿到未支付才开始改，
                // 这才是 CAS 真正要解决的场景（否则一方跑完，另一方根本不会进到争抢）
                bothRead.await(5, TimeUnit.SECONDS);
            }
            return snapshot;
        });
        when(orderTicketUserMapper.selectList(any(Wrapper.class))).thenReturn(buildOrderTicketUserList());
        when(orderTicketUserMapper.update(any(OrderTicketUser.class), any(Wrapper.class))).thenReturn(1);
        // 关键：条件更新语义 —— 只有仍为“未支付”的那一个能改成功
        when(orderMapper.update(any(Order.class), any(Wrapper.class))).thenAnswer(invocation -> {
            Order updateOrder = invocation.getArgument(0);
            return statusInDb.compareAndSet(OrderStatus.NO_PAY.getCode(), updateOrder.getOrderStatus()) ? 1 : 0;
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        Future<Object> payFuture = pool.submit(() -> runTransition(start, OrderStatus.PAY));
        Future<Object> cancelFuture = pool.submit(() -> runTransition(start, OrderStatus.CANCEL));
        start.countDown();

        Object payResult = payFuture.get(10, TimeUnit.SECONDS);
        Object cancelResult = cancelFuture.get(10, TimeUnit.SECONDS);
        pool.shutdown();

        // 恰好一个成功、一个拿到“状态已被变更”（谁赢不定，所以用集合断言）
        List<Object> results = List.of(payResult, cancelResult);
        assertEquals(1, results.stream().filter("ok"::equals).count(), "必须恰好一个赢家：" + results);
        assertEquals(1, results.stream()
                        .filter(result -> Objects.equals(result, BaseCode.ORDER_STATUS_CHANGED.getCode())).count(),
                "输家必须拿到“状态已被变更”而不是其它错误：" + results);
        // 数据库那一行只能变成一个终态
        assertTrue(Objects.equals(statusInDb.get(), OrderStatus.PAY.getCode())
                || Objects.equals(statusInDb.get(), OrderStatus.CANCEL.getCode()));
        // 资源动作（座位收敛/回补）只能执行一次 —— 输家不能碰资源
        verify(orderProgramCacheReverseService, times(1))
                .syncProgramCache(any(), any(), anyMap(), any(), any(), any(), anyList());
    }

    private Object runTransition(CountDownLatch start, OrderStatus target) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        try {
            orderService.updateOrderRelatedData(ORDER_NUMBER, target);
            return "ok";
        } catch (TicketFlowFrameException e) {
            return e.getCode();
        }
    }

    // ==================== checkOrderStatus ====================

    @Test
    void checkOrderStatus空订单抛ORDER_NOT_EXIST() {
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class, () -> orderService.checkOrderStatus(null));
        assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
    }

    @Test
    void checkOrderStatus已取消订单抛ORDER_CANCEL() {
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.checkOrderStatus(buildOrder(OrderStatus.CANCEL.getCode())));
        assertEquals(BaseCode.ORDER_CANCEL.getCode(), e.getCode());
    }

    @Test
    void checkOrderStatus已支付订单抛ORDER_PAY() {
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.checkOrderStatus(buildOrder(OrderStatus.PAY.getCode())));
        assertEquals(BaseCode.ORDER_PAY.getCode(), e.getCode());
    }

    @Test
    void checkOrderStatus已退款订单抛ORDER_REFUND() {
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.checkOrderStatus(buildOrder(OrderStatus.REFUND.getCode())));
        assertEquals(BaseCode.ORDER_REFUND.getCode(), e.getCode());
    }

    @Test
    void checkOrderStatus未支付订单通过校验() {
        assertDoesNotThrow(() -> orderService.checkOrderStatus(buildOrder(OrderStatus.NO_PAY.getCode())));
    }


    // ==================== 取消 initiateCancel ====================

    private OrderCancelDto buildCancelDto() {
        OrderCancelDto orderCancelDto = new OrderCancelDto();
        orderCancelDto.setOrderNumber(ORDER_NUMBER);
        return orderCancelDto;
    }

    @Test
    void initiateCancel订单不存在时抛ORDER_NOT_EXIST() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.initiateCancel(buildCancelDto()));
        assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
    }

    @Test
    void initiateCancel订单不属于当前登录用户时按订单不存在处理且不取消() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        BaseParameterHolder.setParameter(Constant.USER_ID, String.valueOf(USER_ID + 1));
        try {
            TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                    () -> orderService.initiateCancel(buildCancelDto()));
            assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
            verify(orderMapper, never()).update(any(), any(Wrapper.class));
        } finally {
            BaseParameterHolder.removeParameter(Constant.USER_ID);
        }
    }

    @Test
    void initiateCancel订单非未支付状态时抛CAN_NOT_CANCEL() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.PAY.getCode()));
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.initiateCancel(buildCancelDto()));
        assertEquals(BaseCode.CAN_NOT_CANCEL.getCode(), e.getCode());
    }

    @Test
    void initiateCancel未支付订单走真实取消链路() {
        Order order = buildOrder(OrderStatus.NO_PAY.getCode());
        order.setOrderVersion(ProgramOrderVersion.V1_VERSION.getValue());
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(order);
        when(orderTicketUserMapper.selectList(any(Wrapper.class))).thenReturn(buildOrderTicketUserList());
        when(uidGenerator.getUid()).thenReturn(9L);
        when(orderMapper.update(any(Order.class), any(Wrapper.class))).thenReturn(1);
        when(orderTicketUserMapper.update(any(OrderTicketUser.class), any(Wrapper.class))).thenReturn(1);
        when(redisCache.getForHash(any(), anyString(), any())).thenReturn(new SeatVo());
        assertTrue(orderService.initiateCancel(buildCancelDto()));
        verify(orderMapper).update(any(Order.class), any(Wrapper.class));
    }

    // ==================== 支付宝回调 alipayNotify ====================

    private HttpServletRequest buildAlipayRequest(String body) {
        CustomizeRequestWrapper request = mock(CustomizeRequestWrapper.class);
        when(request.getRequestBody()).thenReturn(body);
        return request;
    }

    @Test
    void alipayNotify缺少订单号时返回failure() {
        assertEquals(ALIPAY_NOTIFY_FAILURE_RESULT, orderService.alipayNotify(buildAlipayRequest("trade_no=xxx")));
    }

    @Test
    void alipayNotify订单号格式非法时返回failure且不加锁() {
        String result = orderService.alipayNotify(buildAlipayRequest("out_trade_no=not-a-number"));
        assertEquals(ALIPAY_NOTIFY_FAILURE_RESULT, result);
        verify(serviceLockTool, never()).getLock(any(), anyString(), any());
    }

    @Test
    void alipayNotify取消订单对账数据为空时不退款返回failure() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.CANCEL.getCode()));
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.ok(null));
        String result = orderService.alipayNotify(buildAlipayRequest("out_trade_no=" + ORDER_NUMBER));
        assertEquals(ALIPAY_NOTIFY_FAILURE_RESULT, result);
        verify(orderRefundService, never()).refundClosedOrder(anyString(), any(BigDecimal.class), anyString());
    }

    @Test
    void alipayNotify未取消订单对账数据为空时返回failure() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.ok(null));
        String result = orderService.alipayNotify(buildAlipayRequest("out_trade_no=" + ORDER_NUMBER));
        assertEquals(ALIPAY_NOTIFY_FAILURE_RESULT, result);
        verify(orderLifecycleServiceMock, never()).updateOrderRelatedData(any(), any());
    }

    @Test
    void alipayNotify订单不存在时抛ORDER_NOT_EXIST() {
        NotifyVo notifyVo = new NotifyVo();
        notifyVo.setPayResult(ALIPAY_NOTIFY_SUCCESS_RESULT);
        notifyVo.setOutTradeNo(String.valueOf(ORDER_NUMBER));
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.ok(notifyVo));
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.alipayNotify(buildAlipayRequest("out_trade_no=" + ORDER_NUMBER)));
        assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
    }

    @Test
    void alipayNotify请求订单号与验签订单号不一致时拦截并返回failure且不加锁() {
        NotifyVo notifyVo = new NotifyVo();
        notifyVo.setPayResult(ALIPAY_NOTIFY_SUCCESS_RESULT);
        notifyVo.setOutTradeNo(String.valueOf(ORDER_NUMBER + 999L));
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.ok(notifyVo));

        String result = orderService.alipayNotify(buildAlipayRequest("out_trade_no=" + ORDER_NUMBER));
        assertEquals(ALIPAY_NOTIFY_FAILURE_RESULT, result);
        verify(serviceLockTool, never()).getLock(any(), anyString(), any());
        verify(orderMapper, never()).selectOne(any());
    }

    @Test
    void alipayNotify取消订单且退款成功时返回success() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.CANCEL.getCode()));
        NotifyVo notifyVo = new NotifyVo();
        notifyVo.setPayResult(ALIPAY_NOTIFY_SUCCESS_RESULT);
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.ok(notifyVo));
        when(orderRefundService.refundClosedOrder(anyString(), any(BigDecimal.class), anyString())).thenReturn(true);

        String result = orderService.alipayNotify(buildAlipayRequest("out_trade_no=" + ORDER_NUMBER));

        assertEquals(ALIPAY_NOTIFY_SUCCESS_RESULT, result);
        // 退款细节（幂等键、到账确认、本地收尾）在 OrderRefundService 内，这里只验证回调把结果如实映射成应答
        verify(orderRefundService).refundClosedOrder(String.valueOf(ORDER_NUMBER), new BigDecimal("100.00"),
                PayChannel.ALIPAY.getValue());
        verify(orderMapper, never()).update(any(Order.class), any(Wrapper.class));
    }

    @Test
    void alipayNotify取消订单但退款未确认到账时返回failure() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.CANCEL.getCode()));
        NotifyVo notifyVo = new NotifyVo();
        notifyVo.setPayResult(ALIPAY_NOTIFY_SUCCESS_RESULT);
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.ok(notifyVo));
        when(orderRefundService.refundClosedOrder(anyString(), any(BigDecimal.class), anyString())).thenReturn(false);

        // 钱可能已退、本地没落：必须应答 failure，让支付宝按重试阶梯再来（同一 refundRequestId 不会二次退款）
        String result = orderService.alipayNotify(buildAlipayRequest("out_trade_no=" + ORDER_NUMBER));

        assertEquals(ALIPAY_NOTIFY_FAILURE_RESULT, result);
        verify(orderRefundService).refundClosedOrder(anyString(), any(BigDecimal.class), anyString());
        verify(orderMapper, never()).update(any(Order.class), any(Wrapper.class));
    }

    @Test
    void alipayNotify取消订单对账失败时暂不退款返回failure() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.CANCEL.getCode()));
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.error(10000, "验签失败"));
        String result = orderService.alipayNotify(buildAlipayRequest("out_trade_no=" + ORDER_NUMBER));
        assertEquals(ALIPAY_NOTIFY_FAILURE_RESULT, result);
        verify(orderRefundService, never()).refundClosedOrder(anyString(), any(BigDecimal.class), anyString());
    }

    @Test
    void alipayNotify取消订单对账成功但支付未确认时返回failure() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.CANCEL.getCode()));
        NotifyVo notifyVo = new NotifyVo();
        notifyVo.setPayResult("wait");
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.ok(notifyVo));
        String result = orderService.alipayNotify(buildAlipayRequest("out_trade_no=" + ORDER_NUMBER));
        assertEquals(ALIPAY_NOTIFY_FAILURE_RESULT, result);
        verify(payClient, never()).refund(any(RefundDto.class));
    }

    @Test
    void alipayNotify未取消订单对账成功且支付成功时触发状态流转() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        NotifyVo notifyVo = new NotifyVo();
        notifyVo.setPayResult(ALIPAY_NOTIFY_SUCCESS_RESULT);
        notifyVo.setOutTradeNo(String.valueOf(ORDER_NUMBER));
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.ok(notifyVo));
        String result = orderService.alipayNotify(buildAlipayRequest("out_trade_no=" + ORDER_NUMBER));
        assertEquals(ALIPAY_NOTIFY_SUCCESS_RESULT, result);
        verify(orderLifecycleServiceMock).updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY);
    }

    @Test
    void alipayNotify对账失败时返回failure且不更新订单() {
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.error(10000, "验签失败"));
        String result = orderService.alipayNotify(buildAlipayRequest("out_trade_no=" + ORDER_NUMBER));
        assertEquals(ALIPAY_NOTIFY_FAILURE_RESULT, result);
        verify(orderLifecycleServiceMock, never()).updateOrderRelatedData(any(), any());
        verify(serviceLockTool, never()).getLock(any(), anyString(), any());
    }

    @Test
    void alipayNotify未取消订单对账成功但支付未成功时返回支付结果() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        NotifyVo notifyVo = new NotifyVo();
        notifyVo.setPayResult("wait");
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.ok(notifyVo));
        String result = orderService.alipayNotify(buildAlipayRequest("out_trade_no=" + ORDER_NUMBER));
        assertEquals("wait", result);
        verify(orderLifecycleServiceMock, never()).updateOrderRelatedData(any(), any());
    }

    // ==================== MQ 创建 createMq ====================

    private OrderCreateMq buildCreateMq() {
        OrderCreateMq orderCreateMq = new OrderCreateMq();
        orderCreateMq.setIdentifierId(IDENTIFIER_ID);
        orderCreateMq.setOrderNumber(ORDER_NUMBER);
        orderCreateMq.setProgramId(PROGRAM_ID);
        orderCreateMq.setUserId(USER_ID);
        orderCreateMq.setOrderPrice(new BigDecimal("100.00"));
        orderCreateMq.setOrderVersion(ProgramOrderVersion.V2_VERSION.getValue());
        OrderTicketUserCreateDto ticketUserCreateDto = new OrderTicketUserCreateDto();
        ticketUserCreateDto.setSeatId(SEAT_ID);
        ticketUserCreateDto.setTicketCategoryId(TICKET_CATEGORY_ID);
        ticketUserCreateDto.setTicketUserId(TICKET_USER_ID);
        ticketUserCreateDto.setOrderPrice(new BigDecimal("100.00"));
        orderCreateMq.setOrderTicketUserCreateDtoList(List.of(ticketUserCreateDto));
        return orderCreateMq;
    }

    @Test
    void createMq节目服务锁定失败时抛异常且不写丢弃记录() {
        when(programClient.operateSeatLockAndTicketCategoryRemainNumber(any(ReduceRemainNumberDto.class)))
                .thenReturn(ApiResponse.error(7777, "锁定失败"));
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> orderService.createMq(buildCreateMq()));
        assertEquals(7777, e.getCode());
        // 丢弃记录统一由 CreateOrderConsumer 外层 catch 写入，createMq 内不再重复写入
        verify(redisCache, never()).leftPushForList(any(RedisKeyBuild.class), any());
        verify(programClient, never()).operateProgramData(any());
    }

    @Test
    void createMq建单失败时反向恢复DB扣减并抛出原异常() {
        when(programClient.operateSeatLockAndTicketCategoryRemainNumber(any(ReduceRemainNumberDto.class)))
                .thenReturn(ApiResponse.ok(true));
        when(orderMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        doThrow(new RuntimeException("建单失败")).when(orderMapper).insert(any(Order.class));
        when(programClient.operateProgramData(any(ProgramOperateDataDto.class))).thenReturn(ApiResponse.ok(true));

        RuntimeException e = assertThrows(RuntimeException.class, () -> orderService.createMq(buildCreateMq()));
        assertEquals("建单失败", e.getMessage());

        ArgumentCaptor<ProgramOperateDataDto> captor = ArgumentCaptor.forClass(ProgramOperateDataDto.class);
        verify(programClient).operateProgramData(captor.capture());
        assertEquals(SellStatus.NO_SOLD.getCode(), captor.getValue().getSellStatus());
        assertEquals(List.of(SEAT_ID), captor.getValue().getSeatIdList());
        assertEquals(ProgramOrderVersion.V2_VERSION.getValue(), captor.getValue().getOrderVersion());
        assertEquals(TICKET_CATEGORY_ID, captor.getValue().getTicketCategoryCountDtoList().get(0).getTicketCategoryId());
    }

    @Test
    void createMq建单失败且订单已存在时跳过反向恢复避免释放已建订单座位() {
        when(programClient.operateSeatLockAndTicketCategoryRemainNumber(any(ReduceRemainNumberDto.class)))
                .thenReturn(ApiResponse.ok(true));
        when(orderMapper.selectCount(any(Wrapper.class))).thenReturn(1L);
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        doThrow(new RuntimeException("建单失败")).when(orderMapper).insert(any(Order.class));

        RuntimeException e = assertThrows(RuntimeException.class, () -> orderService.createMq(buildCreateMq()));
        assertEquals("建单失败", e.getMessage());
        // 订单已存在（消息重放等），不执行反向恢复，避免释放已建订单的座位导致超卖
        verify(programClient, never()).operateProgramData(any(ProgramOperateDataDto.class));
    }

    @Test
    void createMq建单失败且反向恢复返回失败时不掩盖原异常() {
        when(programClient.operateSeatLockAndTicketCategoryRemainNumber(any(ReduceRemainNumberDto.class)))
                .thenReturn(ApiResponse.ok(true));
        when(orderMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        doThrow(new RuntimeException("建单失败")).when(orderMapper).insert(any(Order.class));
        when(programClient.operateProgramData(any(ProgramOperateDataDto.class)))
                .thenReturn(ApiResponse.error(8888, "反向恢复失败"));

        RuntimeException e = assertThrows(RuntimeException.class, () -> orderService.createMq(buildCreateMq()));
        assertEquals("建单失败", e.getMessage());
        verify(programClient).operateProgramData(any(ProgramOperateDataDto.class));
    }

    @Test
    void createMq建单失败且反向恢复抛异常时不掩盖原异常() {
        when(programClient.operateSeatLockAndTicketCategoryRemainNumber(any(ReduceRemainNumberDto.class)))
                .thenReturn(ApiResponse.ok(true));
        when(orderMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        doThrow(new RuntimeException("建单失败")).when(orderMapper).insert(any(Order.class));
        doThrow(new RuntimeException("反向异常")).when(programClient).operateProgramData(any(ProgramOperateDataDto.class));

        RuntimeException e = assertThrows(RuntimeException.class, () -> orderService.createMq(buildCreateMq()));
        assertEquals("建单失败", e.getMessage());
    }

    @Test
    void createMq锁定成功时创建订单并写入MQ订单缓存() {
        when(programClient.operateSeatLockAndTicketCategoryRemainNumber(any(ReduceRemainNumberDto.class)))
                .thenReturn(ApiResponse.ok(true));
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        when(uidGenerator.getUid()).thenReturn(1L, 2L, 3L);
        String orderNumber = orderService.createMq(buildCreateMq());
        assertEquals(String.valueOf(ORDER_NUMBER), orderNumber);
        verify(orderMapper).insert(any(Order.class));
        verify(redisCache).set(eq(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_MQ, ORDER_NUMBER)),
                eq(String.valueOf(ORDER_NUMBER)), eq(10L), eq(java.util.concurrent.TimeUnit.MINUTES));
    }

    @Test
    void createMq重复消息_幂等成功返回原订单号() {
        // 第一次消费：无既有订单，正常建单
        // 第二次消费（同 orderNumber 重放）：doCreate 防重 selectOne 命中 → ORDER_EXIST
        //  → createMq 特判为幂等成功返回原订单号，不写 DISCARD_ORDER
        Order existOrder = new Order();
        existOrder.setOrderNumber(ORDER_NUMBER);
        when(programClient.operateSeatLockAndTicketCategoryRemainNumber(any(ReduceRemainNumberDto.class)))
                .thenReturn(ApiResponse.ok(true));
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null, existOrder);
        when(orderMapper.selectCount(any(Wrapper.class))).thenReturn(1L);
        when(uidGenerator.getUid()).thenReturn(1L, 2L, 3L);

        String first = orderService.createMq(buildCreateMq());
        assertEquals(String.valueOf(ORDER_NUMBER), first);

        // 重复消息：不抛异常，幂等返回相同订单号
        String second = orderService.createMq(buildCreateMq());
        assertEquals(String.valueOf(ORDER_NUMBER), second);
        // createMq 内不写 DISCARD_ORDER（真实失败才由 CreateOrderConsumer 外层写入）
        verify(redisCache, never()).leftPushForList(any(RedisKeyBuild.class), any());
    }

    @Test
    void createMq重复消息_幂等成功不触发反向恢复() {
        Order existOrder = new Order();
        existOrder.setOrderNumber(ORDER_NUMBER);
        when(programClient.operateSeatLockAndTicketCategoryRemainNumber(any(ReduceRemainNumberDto.class)))
                .thenReturn(ApiResponse.ok(true));
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(existOrder);
        when(orderMapper.selectCount(any(Wrapper.class))).thenReturn(1L);

        String orderNumber = orderService.createMq(buildCreateMq());

        assertEquals(String.valueOf(ORDER_NUMBER), orderNumber);
        // 幂等重复不执行反向恢复（不回滚已建订单的 DB 座位/余票）
        verify(programClient, never()).operateProgramData(any(ProgramOperateDataDto.class));
    }

    // ==================== 查询 ====================

    @Test
    void get订单不存在时抛ORDER_NOT_EXIST() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(null);
        OrderGetDto orderGetDto = new OrderGetDto();
        orderGetDto.setOrderNumber(ORDER_NUMBER);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class, () -> orderService.get(orderGetDto));
        assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
    }

    @Test
    void get购票人订单为空时抛TICKET_USER_ORDER_NOT_EXIST() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.PAY.getCode()));
        when(orderTicketUserMapper.selectList(any(Wrapper.class))).thenReturn(new ArrayList<>());
        OrderGetDto orderGetDto = new OrderGetDto();
        orderGetDto.setOrderNumber(ORDER_NUMBER);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class, () -> orderService.get(orderGetDto));
        assertEquals(BaseCode.TICKET_USER_ORDER_NOT_EXIST.getCode(), e.getCode());
    }

    @Test
    void get正常时组装座位信息与用户购票人信息() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.PAY.getCode()));
        OrderTicketUser ticketUser1 = new OrderTicketUser();
        ticketUser1.setOrderNumber(ORDER_NUMBER);
        ticketUser1.setTicketCategoryId(TICKET_CATEGORY_ID);
        ticketUser1.setSeatId(SEAT_ID);
        ticketUser1.setTicketUserId(TICKET_USER_ID);
        ticketUser1.setOrderPrice(new BigDecimal("100.00"));
        ticketUser1.setSeatInfo("A排1座");
        OrderTicketUser ticketUser2 = new OrderTicketUser();
        ticketUser2.setOrderNumber(ORDER_NUMBER);
        ticketUser2.setTicketCategoryId(TICKET_CATEGORY_ID);
        ticketUser2.setSeatId(SEAT_ID + 1);
        ticketUser2.setTicketUserId(TICKET_USER_ID + 1);
        ticketUser2.setOrderPrice(new BigDecimal("100.00"));
        ticketUser2.setSeatInfo("A排2座");
        when(orderTicketUserMapper.selectList(any(Wrapper.class))).thenReturn(List.of(ticketUser1, ticketUser2));

        UserGetAndTicketUserListVo userVo = new UserGetAndTicketUserListVo();
        UserVo userVoInfo = new UserVo();
        userVoInfo.setId(USER_ID);
        userVo.setUserVo(userVoInfo);
        TicketUserVo ticketUserVo1 = new TicketUserVo();
        ticketUserVo1.setId(TICKET_USER_ID);
        TicketUserVo ticketUserVo2 = new TicketUserVo();
        ticketUserVo2.setId(TICKET_USER_ID + 1);
        userVo.setTicketUserVoList(List.of(ticketUserVo1, ticketUserVo2));
        when(userClient.getUserAndTicketUserList(any(UserGetAndTicketUserListDto.class))).thenReturn(ApiResponse.ok(userVo));

        OrderGetDto orderGetDto = new OrderGetDto();
        orderGetDto.setOrderNumber(ORDER_NUMBER);
        OrderGetVo vo = orderService.get(orderGetDto);
        assertNotNull(vo.getOrderTicketInfoVoList());
        assertEquals(1, vo.getOrderTicketInfoVoList().size());
        OrderTicketInfoVo infoVo = vo.getOrderTicketInfoVoList().get(0);
        assertEquals("A排1座,A排2座", infoVo.getSeatInfo());
        assertEquals(2, infoVo.getQuantity());
        assertEquals(new BigDecimal("200.00"), infoVo.getRelPrice());
        assertNotNull(vo.getUserAndTicketUserInfoVo());
        assertEquals(USER_ID, vo.getUserAndTicketUserInfoVo().getUserInfoVo().getId());
        assertEquals(2, vo.getUserAndTicketUserInfoVo().getTicketUserInfoVoList().size());
    }

    @Test
    void get用户服务返回失败时抛异常() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.PAY.getCode()));
        when(orderTicketUserMapper.selectList(any(Wrapper.class))).thenReturn(buildOrderTicketUserList());
        when(userClient.getUserAndTicketUserList(any(UserGetAndTicketUserListDto.class))).thenReturn(ApiResponse.error(5000, "用户服务失败"));
        OrderGetDto orderGetDto = new OrderGetDto();
        orderGetDto.setOrderNumber(ORDER_NUMBER);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class, () -> orderService.get(orderGetDto));
        assertEquals(5000, e.getCode());
    }

    @Test
    void get用户服务数据为空时抛RPC_RESULT_DATA_EMPTY() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.PAY.getCode()));
        when(orderTicketUserMapper.selectList(any(Wrapper.class))).thenReturn(buildOrderTicketUserList());
        when(userClient.getUserAndTicketUserList(any(UserGetAndTicketUserListDto.class))).thenReturn(ApiResponse.ok(null));
        OrderGetDto orderGetDto = new OrderGetDto();
        orderGetDto.setOrderNumber(ORDER_NUMBER);
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class, () -> orderService.get(orderGetDto));
        assertEquals(BaseCode.RPC_RESULT_DATA_EMPTY.getCode(), e.getCode());
    }

    @Test
    void get购票人缺失时过滤空条目正常返回() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.PAY.getCode()));
        OrderTicketUser ticketUser1 = new OrderTicketUser();
        ticketUser1.setOrderNumber(ORDER_NUMBER);
        ticketUser1.setTicketCategoryId(TICKET_CATEGORY_ID);
        ticketUser1.setSeatId(SEAT_ID);
        ticketUser1.setTicketUserId(TICKET_USER_ID);
        ticketUser1.setOrderPrice(new BigDecimal("100.00"));
        OrderTicketUser ticketUser2 = new OrderTicketUser();
        ticketUser2.setOrderNumber(ORDER_NUMBER);
        ticketUser2.setTicketCategoryId(TICKET_CATEGORY_ID);
        ticketUser2.setSeatId(SEAT_ID + 1);
        ticketUser2.setTicketUserId(TICKET_USER_ID + 1);
        ticketUser2.setOrderPrice(new BigDecimal("100.00"));
        when(orderTicketUserMapper.selectList(any(Wrapper.class))).thenReturn(List.of(ticketUser1, ticketUser2));

        UserGetAndTicketUserListVo userVo = new UserGetAndTicketUserListVo();
        UserVo userVoInfo = new UserVo();
        userVoInfo.setId(USER_ID);
        userVo.setUserVo(userVoInfo);
        TicketUserVo ticketUserVo1 = new TicketUserVo();
        ticketUserVo1.setId(TICKET_USER_ID);
        userVo.setTicketUserVoList(List.of(ticketUserVo1));
        when(userClient.getUserAndTicketUserList(any(UserGetAndTicketUserListDto.class))).thenReturn(ApiResponse.ok(userVo));

        OrderGetDto orderGetDto = new OrderGetDto();
        orderGetDto.setOrderNumber(ORDER_NUMBER);
        OrderGetVo vo = orderService.get(orderGetDto);
        assertNotNull(vo.getUserAndTicketUserInfoVo());
        assertEquals(1, vo.getUserAndTicketUserInfoVo().getTicketUserInfoVoList().size());
    }

    @Test
    void get常用购票人全部删除时仍正常返回订单详情() {
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(buildOrder(OrderStatus.NO_PAY.getCode()));
        when(orderTicketUserMapper.selectList(any(Wrapper.class))).thenReturn(buildOrderTicketUserList());

        UserGetAndTicketUserListVo userVo = new UserGetAndTicketUserListVo();
        UserVo userVoInfo = new UserVo();
        userVoInfo.setId(USER_ID);
        userVo.setUserVo(userVoInfo);
        userVo.setTicketUserVoList(List.of());
        when(userClient.getUserAndTicketUserList(any(UserGetAndTicketUserListDto.class))).thenReturn(ApiResponse.ok(userVo));

        OrderGetDto orderGetDto = new OrderGetDto();
        orderGetDto.setOrderNumber(ORDER_NUMBER);
        OrderGetVo vo = orderService.get(orderGetDto);
        assertNotNull(vo);
        assertNotNull(vo.getUserAndTicketUserInfoVo());
        assertTrue(vo.getUserAndTicketUserInfoVo().getTicketUserInfoVoList().isEmpty());
    }

    @Test
    void selectList以网关注入的身份为准_忽略请求体伪造的userId() {
        Long forgedUserId = 999L;
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        OrderListDto orderListDto = new OrderListDto();
        orderListDto.setUserId(forgedUserId);
        BaseParameterHolder.setParameter(Constant.USER_ID, String.valueOf(USER_ID));
        when(orderMapper.selectList(any(Wrapper.class))).thenReturn(new ArrayList<>());
        try {
            orderService.selectList(orderListDto);
            org.mockito.ArgumentCaptor<Wrapper<Order>> captor =
                    org.mockito.ArgumentCaptor.forClass(Wrapper.class);
            verify(orderMapper).selectList(captor.capture());
            AbstractWrapper<Order, ?, ?> wrapper = (AbstractWrapper<Order, ?, ?>) captor.getValue();
            wrapper.getSqlSegment();
            java.util.Collection<Object> params = wrapper.getParamNameValuePairs().values();
            assertTrue(params.contains(USER_ID), "查询条件必须使用登录用户 id");
            assertFalse(params.contains(forgedUserId), "查询条件不得使用请求体里的 userId");
        } finally {
            BaseParameterHolder.removeParameter(Constant.USER_ID);
        }
    }

    @Test
    void accountOrderCount以网关注入的身份为准_忽略请求体伪造的userId() {
        Long forgedUserId = 999L;
        Long programId = 2024L;
        BaseParameterHolder.setParameter(Constant.USER_ID, String.valueOf(USER_ID));
        when(orderMapper.accountOrderCount(anyLong(), anyLong())).thenReturn(2);
        try {
            AccountOrderCountDto dto = new AccountOrderCountDto();
            dto.setUserId(forgedUserId);
            dto.setProgramId(programId);
            AccountOrderCountVo vo = orderService.accountOrderCount(dto);
            assertEquals(2, vo.getCount());
            verify(orderMapper).accountOrderCount(USER_ID, programId);
            verify(orderMapper, never()).accountOrderCount(forgedUserId, programId);
        } finally {
            BaseParameterHolder.removeParameter(Constant.USER_ID);
        }
    }

    @Test
    void get订单不属于当前登录用户时按订单不存在处理() {
        Order order = buildOrder(OrderStatus.NO_PAY.getCode());
        order.setUserId(USER_ID);
        when(orderMapper.selectOne(any(Wrapper.class))).thenReturn(order);
        BaseParameterHolder.setParameter(Constant.USER_ID, String.valueOf(USER_ID + 1));
        try {
            OrderGetDto orderGetDto = new OrderGetDto();
            orderGetDto.setOrderNumber(ORDER_NUMBER);
            TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                    () -> orderService.get(orderGetDto));
            assertEquals(BaseCode.ORDER_NOT_EXIST.getCode(), e.getCode());
            verify(orderTicketUserMapper, never()).selectList(any(Wrapper.class));
        } finally {
            BaseParameterHolder.removeParameter(Constant.USER_ID);
        }
    }

    @Test
    void selectList订单列表为空时返回空列表且不查询聚合数据() {
        OrderListDto orderListDto = new OrderListDto();
        orderListDto.setUserId(USER_ID);
        when(orderMapper.selectList(any(Wrapper.class))).thenReturn(new ArrayList<>());
        List<OrderListVo> result = orderService.selectList(orderListDto);
        assertTrue(result.isEmpty());
        verify(orderTicketUserMapper, never()).selectOrderTicketUserAggregate(anyList());
    }

    @Test
    void selectList正常时填充购票人数() {
        OrderListDto orderListDto = new OrderListDto();
        orderListDto.setUserId(USER_ID);
        Order order = buildOrder(OrderStatus.NO_PAY.getCode());
        when(orderMapper.selectList(any(Wrapper.class))).thenReturn(List.of(order));
        OrderTicketUserAggregate aggregate = new OrderTicketUserAggregate();
        aggregate.setOrderNumber(ORDER_NUMBER);
        aggregate.setOrderTicketUserCount(2);
        when(orderTicketUserMapper.selectOrderTicketUserAggregate(anyList())).thenReturn(List.of(aggregate));
        List<OrderListVo> result = orderService.selectList(orderListDto);
        assertEquals(1, result.size());
        assertEquals(2, result.get(0).getTicketCount());
    }

    @Test
    void accountOrderCount返回统计数量() {
        AccountOrderCountDto accountOrderCountDto = new AccountOrderCountDto();
        accountOrderCountDto.setUserId(USER_ID);
        accountOrderCountDto.setProgramId(PROGRAM_ID);
        when(orderMapper.accountOrderCount(USER_ID, PROGRAM_ID)).thenReturn(3);
        AccountOrderCountVo vo = orderService.accountOrderCount(accountOrderCountDto);
        assertEquals(3, vo.getCount());
    }

    @Test
    void getCache返回MQ订单缓存值() {
        OrderGetDto orderGetDto = new OrderGetDto();
        orderGetDto.setOrderNumber(ORDER_NUMBER);
        when(redisCache.get(any(RedisKeyBuild.class), eq(String.class))).thenReturn(String.valueOf(ORDER_NUMBER));
        String result = orderService.getCache(orderGetDto);
        assertEquals(String.valueOf(ORDER_NUMBER), result);
        verify(redisCache).get(eq(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_MQ, ORDER_NUMBER)), eq(String.class));
    }
}
