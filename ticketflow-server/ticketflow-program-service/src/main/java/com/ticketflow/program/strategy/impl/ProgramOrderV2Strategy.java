package com.ticketflow.program.strategy.impl;

import com.ticketflow.core.RepeatExecuteLimitConstants;
import com.ticketflow.program.dto.ProgramOrderCreateDto;
import com.ticketflow.enums.CompositeCheckType;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.composite.CompositeContainer;
import com.ticketflow.redisson.repeatexecutelimit.annotation.RepeatExecuteLimit;
import com.ticketflow.program.observability.ProgramQpsMeter;
import com.ticketflow.program.service.order.OrderRequestIdempotencyService;
import com.ticketflow.program.service.order.ProgramOrderService;
import com.ticketflow.program.service.domain.CreateOrderTemporaryData;
import com.ticketflow.program.strategy.BaseProgramOrder;
import com.ticketflow.program.strategy.ProgramOrderStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import static com.ticketflow.core.DistributedLockConstants.PROGRAM_ORDER_CREATE_V2;

/**
 * V2 订单创建策略——异步 + Kafka。
 * <p>
 * 最高性能版本。使用 BaseProgramOrder.localLockExecute() 在票档本地锁内完成 Lua 扣减，
 * 锁外调用 ProgramOrderService.createNewAsyncAfterLock()：
 * 校验通过后 → 将订单创建消息发往 Kafka → 异步消费完成 DB 写入。
 * <p>
 * V1 同步路径已关闭；V2 将写操作剥离到 Kafka 消费者，释放请求线程。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProgramOrderV2Strategy implements ProgramOrderStrategy {

    private final ProgramOrderService programOrderService;
    private final BaseProgramOrder baseProgramOrder;
    private final CompositeContainer compositeContainer;
    private final OrderRequestIdempotencyService orderRequestIdempotencyService;
    private final ProgramQpsMeter programQpsMeter;
    /**
     * 创建订单（V2 异步 Kafka 版本）
     *
     * <pre>
     * 防重 → 校验链 → 锁外预热缓存 → 锁内只做 Lua 原子扣减 → 锁外发 Kafka + 投递延迟取消
     * </pre>
     *
     * 两个“挪出临界区”的设计都是为了缩短锁持有时间：
     * 一是缓存预热（冷缓存时要读整张座位表，放在锁内会把后面的请求全部堵到 tryLock 超时），
     * 二是 Kafka 发送确认（网络操作，同步等待会放大锁竞争失败）。
     *
     * @param programOrderCreateDto 订单创建参数
     * @return 订单编号
     */
    @RepeatExecuteLimit(
            name = RepeatExecuteLimitConstants.CREATE_PROGRAM_ORDER,
            keys = {"#programOrderCreateDto.userId", "#programOrderCreateDto.programId"})  // ① 防重
    @Override
    public String createOrder(ProgramOrderCreateDto programOrderCreateDto) {
        // 按节目计数（进程内 top-N 聚合，标签基数封顶）：判断"单个节目是否打满一个分片"的依据。
        // 放在幂等闸之前：双击/重试同样占用分片容量，只统计真实下单会低估压力。
        programQpsMeter.record(programOrderCreateDto.getProgramId());
        // ① 幂等闸：同一个 requestId 只会真正下一次单，重复请求直接拿到原订单号。
        //    放在最外层：双击/重试的重复请求连校验链和缓存预热都不该再跑一遍。
        return orderRequestIdempotencyService.execute(
                programOrderCreateDto.getUserId(), programOrderCreateDto.getRequestId(),
                () -> doCreateOrder(programOrderCreateDto));
    }

    private String doCreateOrder(ProgramOrderCreateDto programOrderCreateDto) {
        compositeContainer.execute(CompositeCheckType.PROGRAM_ORDER_CREATE_CHECK.getValue(), programOrderCreateDto); // ② 复合校验链
        // ③ 锁外：先确保座位/余票缓存就绪。冷缓存时这一步要读整张座位表写进 Redis，
        //    是重活；放在锁内会让第一批请求占满锁，后面的请求全部 tryLock(3s) 失败。
        programOrderService.ensureProgramCacheReady(programOrderCreateDto);
        // ④ 扣减：③ 刚校验过缓存，这里传 true 跳过重复探测（省一次 4-key pipeline 往返）
        CreateOrderTemporaryData createOrderTemporaryData = baseProgramOrder.localLockExecute(
                PROGRAM_ORDER_CREATE_V2, programOrderCreateDto,
                () -> programOrderService.prepareProgramCacheForCreate(programOrderCreateDto, true));
        return programOrderService.createNewAsyncAfterLock(programOrderCreateDto, createOrderTemporaryData,
                ProgramOrderVersion.V2_VERSION.getValue()); // ⑤ 锁外：发 Kafka + 投递延迟取消
    }

    /**
     * 获取版本号
     *
     * @return V2_VERSION 对应的版本标识
     */
    @Override
    public String version() {
        return ProgramOrderVersion.V2_VERSION.getVersion();
    }
}