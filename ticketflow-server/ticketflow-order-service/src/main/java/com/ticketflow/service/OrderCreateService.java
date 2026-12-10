package com.ticketflow.service;

import cn.hutool.core.bean.BeanUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.client.ProgramClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.domain.OrderCreateMq;
import com.ticketflow.dto.OrderCreateCommand;
import com.ticketflow.dto.OrderTicketUserCreateDto;
import com.ticketflow.dto.ProgramOperateDataDto;
import com.ticketflow.dto.ReduceRemainNumberDto;
import com.ticketflow.dto.TicketCategoryCountDto;
import com.ticketflow.entity.Order;
import com.ticketflow.entity.OrderProgram;
import com.ticketflow.entity.OrderTicketUser;
import com.ticketflow.entity.OrderTicketUserRecord;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.RecordType;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.NonRetryableOrderException;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.OrderMapper;
import com.ticketflow.mapper.OrderProgramMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.repeatexecutelimit.annotion.RepeatExecuteLimit;
import com.ticketflow.toolkit.UidGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.ticketflow.core.RepeatExecuteLimitConstants.CREATE_PROGRAM_ORDER_MQ;

/**
 * 订单落库与异步建单入口。
 * <p>
 * Feign 预扣和本地建单事务的边界保持原样：远程扣减在事务外，订单落库由
 * {@link TransactionTemplate} 显式圈定；建单失败后的反向恢复只做补偿，不覆盖原始异常。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCreateService {

    /**
     * 确定性业务失败码：重试不会改变结果，直接进 DISCARD_ORDER 留痕 + 对账。
     * <p>
     * 刻意不包含 {@code CACHE_NOT_READY(40039)} 与 {@code SERVICE_LOCK_FAIL(70005)}：
     * 前者是缓存重建窗口，后者是并发争抢，两者都会在几百毫秒到几秒内自愈，
     * 按不可重试处理等于把可恢复故障变成用户丢单。
     */
    private static final Set<Integer> NON_RETRYABLE_ORDER_CODES = Set.of(
            BaseCode.SEAT_NOT_EXIST.getCode(),
            BaseCode.SEAT_LOCK.getCode(),
            BaseCode.SEAT_SOLD.getCode(),
            BaseCode.SEAT_IS_NOT_NOT_SOLD.getCode(),
            BaseCode.SEAT_IS_NOT_NOT_LOCK.getCode(),
            BaseCode.TICKET_REMAIN_NUMBER_NOT_SUFFICIENT.getCode(),
            BaseCode.TICKET_CATEGORY_NOT_EXIST_V2.getCode(),
            BaseCode.PRICE_ERROR.getCode(),
            BaseCode.ORDER_NOT_EXIST.getCode(),
            BaseCode.ORDER_CANCEL.getCode(),
            BaseCode.ORDER_PAY.getCode(),
            BaseCode.ORDER_REFUND.getCode(),
            BaseCode.ORDER_EXIST.getCode(),
            BaseCode.TICKET_USER_ORDER_NOT_EXIST.getCode(),
            BaseCode.PROGRAM_ORDER_STRATEGY_NOT_EXIST.getCode(),
            BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT.getCode(),
            BaseCode.ORDER_STATUS_CHANGED.getCode(),
            BaseCode.CAN_NOT_CANCEL.getCode()
    );

    private final UidGenerator uidGenerator;
    private final OrderMapper orderMapper;
    private final OrderTicketUserService orderTicketUserService;
    private final OrderTicketUserRecordService orderTicketUserRecordService;
    private final OrderProgramMapper orderProgramMapper;
    private final ProgramClient programClient;
    private final RedisCache redisCache;
    private final TransactionTemplate transactionTemplate;

    @Transactional(rollbackFor = Exception.class)
    public String createByMq(OrderCreateMq orderCreateMq) {
        return doCreate(orderCreateMq);
    }

    @Transactional(rollbackFor = Exception.class)
    public String doCreate(OrderCreateCommand orderCreateDomain) {
        LambdaQueryWrapper<Order> orderLambdaQueryWrapper =
                Wrappers.lambdaQuery(Order.class).eq(Order::getOrderNumber, orderCreateDomain.getOrderNumber());
        //如果订单存在了，那么直接拒绝
        Order oldOrder = orderMapper.selectOne(orderLambdaQueryWrapper);
        if (Objects.nonNull(oldOrder)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_EXIST);
        }
        Order order = new Order();
        BeanUtil.copyProperties(orderCreateDomain, order);
        order.setId(uidGenerator.getUid());
        order.setDistributionMode("电子票");
        order.setTakeTicketMode("请使用购票人身份证直接入场");
        //购票人订单对象
        List<OrderTicketUser> orderTicketUserList = new ArrayList<>();
        //购票人订单记录对象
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
            orderTicketUserRecord.setRecordTypeValue(RecordType.REDUCE.getValue());
            orderTicketUserRecordList.add(orderTicketUserRecord);
        }
        //插入主订单
        orderMapper.insert(order);
        //插入购票人订单
        orderTicketUserService.saveBatch(orderTicketUserList);
        //插入购票人订单记录
        orderTicketUserRecordService.saveBatch(orderTicketUserRecordList);
        //插入订单节目
        OrderProgram orderProgram = new OrderProgram();
        orderProgram.setId(uidGenerator.getUid());
        orderProgram.setProgramId(order.getProgramId());
        orderProgram.setOrderNumber(order.getOrderNumber());
        orderProgram.setIdentifierId(order.getIdentifierId());
        orderProgramMapper.insert(orderProgram);
        // 单账号限购计数已在 program-service 的 Lua 脚本中原子递增并设置 TTL，此处不再二次累加。
        return String.valueOf(order.getOrderNumber());
    }

    // V2 Kafka 消费者入口：先 Feign 锁定 program 侧的座位+库存，再在本事务建 DB 订单。
    // 重复消息由前置 selectOne、DB 唯一索引与 ORDER_EXIST 幂等特判共同兜底。
    @RepeatExecuteLimit(name = CREATE_PROGRAM_ORDER_MQ, keys = {"#orderCreateMq.orderNumber"}, durationTime = 0)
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
        if (Objects.nonNull(e.getCode()) && NON_RETRYABLE_ORDER_CODES.contains(e.getCode())) {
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
