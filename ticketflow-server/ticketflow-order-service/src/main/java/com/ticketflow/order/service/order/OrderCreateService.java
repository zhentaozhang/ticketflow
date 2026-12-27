package com.ticketflow.order.service.order;

import cn.hutool.core.bean.BeanUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.client.ProgramClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.contract.dto.OrderCreateCommand;
import com.ticketflow.contract.dto.OrderTicketUserCreateDto;
import com.ticketflow.contract.dto.ProgramOperateDataDto;
import com.ticketflow.contract.dto.ReduceRemainNumberDto;
import com.ticketflow.contract.dto.TicketCategoryCountDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderProgram;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.order.entity.OrderTicketUserRecord;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.RecordType;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.order.exception.NonRetryableOrderException;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderProgramMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.repeatlimit.annotation.RepeatLimit;
import com.ticketflow.idgenerator.UidGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.ticketflow.constant.RepeatLimitBizNames.CREATE_PROGRAM_ORDER_MQ;

/**
 * 订单落库与异步建单入口。
 * <p>
 * Feign 预扣和本地建单事务的边界：远程扣减在事务外，订单落库由
 * {@link TransactionTemplate} 显式圈定；建单失败后的反向恢复只做补偿，不覆盖原始异常。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCreateService {

    /**
     * 确定性业务失败判定。
     * <p>
     * <b>由错误码类别派生</b>，不手写码集合：类别 05（并发争抢/限流/限额）与 06（外部依赖暂不可用）
     * 会在几百毫秒到几秒内自愈，其余类别重试不改变结果。
     * <p>
     * {@code CACHE_NOT_READY}（缓存重建窗口）归 DEPENDENCY、{@code SERVICE_LOCK_FAIL}（并发争抢）归 CONCURRENCY，
     * 派生结果都是「可重试」，不会把可恢复故障变成用户丢单。
     * 这条判定边界由 {@code BaseCodeContractTest#retryableDerivationMatchesLegacySemantics} 守住。
     */
    private static boolean isNonRetryable(TicketFlowFrameException e) {
        if (Objects.isNull(e.getCode())) {
            // 没有 code 说明是意料之外的路径，按可重试处理（重试无害，丢弃有损）
            return false;
        }
        BaseCode baseCode = BaseCode.getRc(e.getCode());
        if (Objects.isNull(baseCode)) {
            return false;
        }
        return !baseCode.isRetryable();
    }
    private final UidGenerator uidGenerator;
    private final OrderMapper orderMapper;
    private final TicketUserService ticketUserService;
    private final TicketUserRecordService ticketUserRecordService;
    private final OrderProgramMapper orderProgramMapper;
    private final ProgramClient programClient;
    private final RedisCache redisCache;
    private final TransactionTemplate transactionTemplate;

    /**
     * 事务内建单：写入主订单、购票人明细、流水与订单节目关联；订单号已存在抛 {@code ORDER_EXIST}。
     *
     * @param orderCreateMq Kafka 建单消息
     * @return 订单号字符串
     */
    @Transactional(rollbackFor = Exception.class)
    public String createByMq(OrderCreateMq orderCreateMq) {
        return doCreate(orderCreateMq);
    }

    /**
     * 事务内建单（命令对象版本）：订单号已存在抛 {@code ORDER_EXIST}，
     * 同一事务写入主订单、购票人明细、流水与订单节目；限购计数已在节目服务 Lua 中完成，此处不再累加。
     *
     * @param orderCreateDomain 建单命令
     * @return 订单号字符串
     * @throws TicketFlowFrameException 订单号已存在（{@code ORDER_EXIST}）
     */
    @Transactional(rollbackFor = Exception.class)
    public String doCreate(OrderCreateCommand orderCreateDomain) {
        LambdaQueryWrapper<Order> orderLambdaQueryWrapper =
                Wrappers.lambdaQuery(Order.class).eq(Order::getOrderNumber, orderCreateDomain.getOrderNumber());
        // 订单已存在：直接拒绝
        Order oldOrder = orderMapper.selectOne(orderLambdaQueryWrapper);
        if (Objects.nonNull(oldOrder)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_EXIST);
        }
        Order order = new Order();
        BeanUtil.copyProperties(orderCreateDomain, order);
        order.setId(uidGenerator.getUid());
        order.setDistributionMode("电子票");
        order.setTakeTicketMode("请使用购票人身份证直接入场");
        // 购票人明细
        List<OrderTicketUser> orderTicketUserList = new ArrayList<>();
        // 购票人流水
        List<OrderTicketUserRecord> orderTicketUserRecordList = new ArrayList<>();
        for (OrderTicketUserCreateDto orderTicketUserCreateDto : orderCreateDomain.getOrderTicketUserCreateDtoList()) {
            OrderTicketUser orderTicketUser = new OrderTicketUser();
            BeanUtil.copyProperties(orderTicketUserCreateDto, orderTicketUser);
            orderTicketUser.setId(uidGenerator.getUid());
            orderTicketUserList.add(orderTicketUser);

            OrderTicketUserRecord orderTicketUserRecord = new OrderTicketUserRecord();
            BeanUtil.copyProperties(orderTicketUserCreateDto, orderTicketUserRecord);
            orderTicketUserRecord.setIdentifierId(orderCreateDomain.getIdentifierId());
            orderTicketUserRecord.setTicketUserOrderId(orderTicketUser.getId());
            orderTicketUserRecord.setRecordTypeCode(RecordType.REDUCE.getCode());
            orderTicketUserRecordList.add(orderTicketUserRecord);
        }
        // 主订单、购票人明细、流水、订单节目在同一事务内落库
        orderMapper.insert(order);
        ticketUserService.saveBatch(orderTicketUserList);
        ticketUserRecordService.saveBatch(orderTicketUserRecordList);
        OrderProgram orderProgram = new OrderProgram();
        orderProgram.setId(uidGenerator.getUid());
        orderProgram.setProgramId(order.getProgramId());
        orderProgram.setOrderNumber(order.getOrderNumber());
        orderProgram.setIdentifierId(order.getIdentifierId());
        orderProgramMapper.insert(orderProgram);
        // 单账号限购计数已在 program-service 的 Lua 脚本中原子递增并设置 TTL，此处不再二次累加。
        return String.valueOf(order.getOrderNumber());
    }

    /**
     * V2 Kafka 建单：幂等前置检查 → Feign 锁座扣余票（事务外）→ 本地事务建单
     * （失败时反向恢复节目侧 DB 与锁座凭据）→ 写 10 分钟完成标记。
     * <p>
     * 重复消息按订单号幂等返回已有订单；确定性业务失败包装为
     * {@link NonRetryableOrderException}，其余异常原样抛出供消费端重试。
     *
     * @param orderCreateMq Kafka 建单消息
     * @return 订单号字符串
     * @throws TicketFlowFrameException 远程锁座扣余票失败（透传节目服务错误码）或本地建单失败（已先反向恢复节目数据）
     */
    @RepeatLimit(name = CREATE_PROGRAM_ORDER_MQ, keys = {"#orderCreateMq.orderNumber"}, durationTime = 0)
    public String createMq(OrderCreateMq orderCreateMq) {
        // 幂等前置校验必须早于远程扣减，否则重复消息会再次锁定座位。
        Order existingOrder = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, orderCreateMq.getOrderNumber()));
        if (Objects.nonNull(existingOrder)) {
            log.info("重复建单消息 幂等成功 订单号 : {}", orderCreateMq.getOrderNumber());
            return String.valueOf(existingOrder.getOrderNumber());
        }
        List<OrderTicketUserCreateDto> orderTicketUserCreateDtoList = orderCreateMq.getOrderTicketUserCreateDtoList();
        String orderNumber;
        try {
            Map<Long, Long> countMap = orderTicketUserCreateDtoList.stream()
                    .collect(Collectors.groupingBy(OrderTicketUserCreateDto::getTicketCategoryId, Collectors.counting()));
            List<TicketCategoryCountDto> ticketCountList = countMap.entrySet().stream()
                    .map(entry -> new TicketCategoryCountDto(entry.getKey(), entry.getValue()))
                    .toList();
            // 远程扣减放在本地事务外，避免网络 IO 占用 Hikari 连接。
            ReduceRemainNumberDto reduceRemainNumberDto = new ReduceRemainNumberDto();
            reduceRemainNumberDto.setOrderNumber(orderCreateMq.getOrderNumber());
            reduceRemainNumberDto.setProgramId(orderCreateMq.getProgramId());
            reduceRemainNumberDto.setSellStatus(SellStatus.LOCK.getCode());
            reduceRemainNumberDto.setSeatIdList(orderTicketUserCreateDtoList.stream()
                    .map(OrderTicketUserCreateDto::getSeatId).collect(Collectors.toList()));
            reduceRemainNumberDto.setTicketCategoryCountDtoList(ticketCountList);
            ApiResponse<Boolean> programApiResponse =
                    programClient.operateSeatLockAndTicketCategoryRemainNumber(reduceRemainNumberDto);
            if (!Objects.equals(programApiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
                // 丢弃记录统一由 CreateOrderConsumer 外层 catch 写入，此处不再重复写入。
                throw new TicketFlowFrameException(programApiResponse);
            }
            try {
                orderNumber = createOrderInTransaction(orderCreateMq);
            } catch (Exception e) {
                // Feign 已扣减但本地建单事务回滚，必须显式反向恢复远端 DB。
                rollbackProgramDataByCreateFail(orderCreateMq, reduceRemainNumberDto);
                throw e;
            }
        } catch (TicketFlowFrameException e) {
            if (Objects.equals(e.getCode(), BaseCode.ORDER_EXIST.getCode())) {
                Order existOrder = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                        .eq(Order::getOrderNumber, orderCreateMq.getOrderNumber()));
                if (Objects.nonNull(existOrder)) {
                    log.info("重复建单消息 幂等成功 订单号 : {}", orderCreateMq.getOrderNumber());
                    return String.valueOf(existOrder.getOrderNumber());
                }
            }
            throw classifyCreateException(e);
        }
        // 终态轮询标记放在事务提交之后，避免建单回滚也留下成功标记。
        redisCache.set(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.ORDER_MQ, orderNumber),
                orderNumber, 10, TimeUnit.MINUTES);
        return orderNumber;
    }

    private RuntimeException classifyCreateException(TicketFlowFrameException e) {
        if (isNonRetryable(e)) {
            return new NonRetryableOrderException(e.getCode(), e.getMessage(), e);
        }
        return e;
    }

    private String createOrderInTransaction(OrderCreateMq orderCreateMq) {
        return transactionTemplate.execute(status -> createByMq(orderCreateMq));
    }

    /**
     * 建单失败后的 DB 反向恢复。补偿失败仅记日志，不掩盖原建单异常。
     */
    private void rollbackProgramDataByCreateFail(OrderCreateMq orderCreateMq,
                                                  ReduceRemainNumberDto reduceRemainNumberDto) {
        try {
            Long orderCount = orderMapper.selectCount(Wrappers.lambdaQuery(Order.class)
                    .eq(Order::getOrderNumber, orderCreateMq.getOrderNumber()));
            if (orderCount > 0) {
                log.info("建单失败反向恢复跳过 订单已存在 订单号 : {}", orderCreateMq.getOrderNumber());
                return;
            }
            ProgramOperateDataDto programOperateDataDto = new ProgramOperateDataDto();
            programOperateDataDto.setProgramId(orderCreateMq.getProgramId());
            programOperateDataDto.setSeatIdList(reduceRemainNumberDto.getSeatIdList());
            programOperateDataDto.setTicketCategoryCountDtoList(reduceRemainNumberDto.getTicketCategoryCountDtoList());
            programOperateDataDto.setSellStatus(SellStatus.NO_SOLD.getCode());
            programOperateDataDto.setOrderVersion(orderCreateMq.getOrderVersion());
            programOperateDataDto.setOrderNumber(orderCreateMq.getOrderNumber());
            programOperateDataDto.setOperateStatus(OrderStatus.CANCEL.getCode());
            ApiResponse<Boolean> programApiResponse = programClient.operateProgramData(programOperateDataDto);
            if (!Objects.equals(programApiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
                log.error("建单失败反向恢复DB失败 订单号 : {} 响应 : {}",
                        orderCreateMq.getOrderNumber(), JSON.toJSONString(programApiResponse));
            }
            RedisKeyBuild lockRecordKey = RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_ORDER_LOCK_RECORD,
                    orderCreateMq.getProgramId(),
                    orderCreateMq.getOrderNumber());
            redisCache.del(lockRecordKey);
        } catch (Exception e) {
            log.error("建单失败反向恢复DB异常 订单号 : {}", orderCreateMq.getOrderNumber(), e);
        }
    }
}
