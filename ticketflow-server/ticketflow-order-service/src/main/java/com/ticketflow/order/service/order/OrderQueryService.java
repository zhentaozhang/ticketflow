package com.ticketflow.order.service.order;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollectionUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.client.UserClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.constant.Constant;
import com.ticketflow.contract.dto.AccountOrderCountDto;
import com.ticketflow.order.dto.OrderGetDto;
import com.ticketflow.order.dto.OrderListDto;
import com.ticketflow.contract.dto.UserGetAndTicketUserListDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.order.entity.OrderTicketUserAggregate;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.threadlocal.BaseParameterHolder;
import com.ticketflow.threadlocal.RequestIdentity;
import com.ticketflow.util.StringUtil;
import com.ticketflow.contract.vo.AccountOrderCountVo;
import com.ticketflow.order.vo.OrderGetVo;
import com.ticketflow.order.vo.OrderListVo;
import com.ticketflow.contract.vo.OrderTicketInfoVo;
import com.ticketflow.contract.vo.TicketUserInfoVo;
import com.ticketflow.contract.vo.TicketUserVo;
import com.ticketflow.contract.vo.UserAndTicketUserInfoVo;
import com.ticketflow.contract.vo.UserGetAndTicketUserListVo;
import com.ticketflow.contract.vo.UserInfoVo;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 订单只读查询与归属校验。
 * <p>
 * 从 {@link OrderService} 拆出，避免查询逻辑与下单/支付/状态机争用同一个大类；
 * 所有读取口径仍以网关注入的当前用户为准，跨用户统一返回订单不存在。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderQueryService {

    private static final int ORDER_LIST_DEFAULT_PAGE_SIZE = 20;
    private static final int ORDER_LIST_MAX_PAGE_SIZE = 50;

    private final OrderMapper orderMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;
    private final UserClient userClient;

    /**
     * 指标可选注入：查询服务在部分测试上下文里没有 actuator，缺了它不能让整个上下文起不来。
     */
    @Autowired(required = false)
    private MeterRegistry meterRegistry;

    /**
     * 当前用户的订单分页列表：按创建时间倒序，默认每页 20、上限 50，并补齐每单购票人数量。
     * <p>
     * 用户身份以网关注入为准；页码按分桶记指标（深分页观测），查询条件命中 userId 分片键。
     *
     * @param orderListDto 分页与用户参数
     * @return 订单列表（无数据返回空列表）
     */
    public List<OrderListVo> selectList(OrderListDto orderListDto) {
        Long queryUserId = resolveCurrentUserId(orderListDto.getUserId());
        int page = Objects.isNull(orderListDto.getPage()) || orderListDto.getPage() < 1
                ? 1 : orderListDto.getPage();
        int size = Objects.isNull(orderListDto.getSize()) || orderListDto.getSize() < 1
                ? ORDER_LIST_DEFAULT_PAGE_SIZE
                : Math.min(orderListDto.getSize(), ORDER_LIST_MAX_PAGE_SIZE);
        // 分页深度分桶：深分页（limit offset,size）在分片广播下每张物理表都要先丢弃前 N 行，
        // 是否值得改 keyset 分页取决于"用户实际翻到多深"。打页码本身是无界标签，所以分桶。
        BusinessMetrics.increment(meterRegistry, Metrics.ORDER_LIST_PAGE_BUCKET,
                Metrics.PAGE_BUCKET, pageBucket(page));
        long offset = (long) (page - 1) * size;
        LambdaQueryWrapper<Order> orderLambdaQueryWrapper =
                Wrappers.lambdaQuery(Order.class)
                        .eq(Order::getUserId, queryUserId)
                        .orderByDesc(Order::getCreateOrderTime)
                        .last("limit " + offset + "," + size);
        List<Order> orderList = orderMapper.selectList(orderLambdaQueryWrapper);
        if (CollectionUtil.isEmpty(orderList)) {
            return new ArrayList<>();
        }
        List<OrderListVo> orderListVos = BeanUtil.copyToList(orderList, OrderListVo.class);
        List<OrderTicketUserAggregate> aggregates = orderTicketUserMapper.selectOrderTicketUserAggregate(
                orderList.stream().map(Order::getOrderNumber).collect(Collectors.toList()));
        Map<Long, Integer> countMap = aggregates.stream()
                .collect(Collectors.toMap(OrderTicketUserAggregate::getOrderNumber,
                        OrderTicketUserAggregate::getOrderTicketUserCount, (left, right) -> right));
        for (OrderListVo orderListVo : orderListVos) {
            orderListVo.setTicketCount(countMap.get(orderListVo.getOrderNumber()));
        }
        return orderListVos;
    }

    /**
     * 订单是否存在（内部接口，供 program-service 的孤儿锁座回收使用）。
     * <p>
     * 两个条件都是 {@code d_order} 的分片键，因此是单分片点查，不会广播 16 张表。
     * 刻意不返回订单内容：调用方只需要一个布尔值，多查的字段都是无谓的读放大。
     *
     * @param orderExistsDto 用户 id + 订单号
     * @return 是否存在
     */
    public Boolean exists(com.ticketflow.contract.dto.OrderExistsDto orderExistsDto) {
        Long count = orderMapper.selectCount(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getUserId, orderExistsDto.getUserId())
                .eq(Order::getOrderNumber, orderExistsDto.getOrderNumber()));
        return count != null && count > 0;
    }

    /**
     * 页码 → 分桶标签。桶边界按"深分页是否开始变痛"划，而不是等宽。
     */
    private static String pageBucket(int page) {
        if (page <= 1) {
            return Metrics.PAGE_BUCKET_1;
        }
        if (page <= 3) {
            return Metrics.PAGE_BUCKET_2_3;
        }
        if (page <= 5) {
            return Metrics.PAGE_BUCKET_4_5;
        }
        if (page <= 10) {
            return Metrics.PAGE_BUCKET_6_10;
        }
        return Metrics.PAGE_BUCKET_DEEP;
    }

    /**
     * 订单详情：订单主表 + 购票人 + 用户/常用购票人聚合。
     * <p>
     * 三个隐含约定：
     * <ul>
     *   <li>先校验归属再查购票人，越权请求不会因后续数据缺失而得到不同错误；</li>
     *   <li>同价票按 {@code orderPrice} 分组合并为一条明细，座位信息逗号拼接；</li>
     *   <li>用户服务返回的购票人里找不到对应记录时直接跳过，聚合结果允许缺人，不因此报错。</li>
     * </ul>
     * 读路径中包含一次 Feign 调用，方法本身不开事务，避免远程耗时占住数据库连接。
     * @throws TicketFlowFrameException 订单不存在或非本人（{@code ORDER_NOT_EXIST}）、购票人明细缺失（{@code TICKET_USER_ORDER_NOT_EXIST}）、用户服务返回异常或用户不存在
     */
    public OrderGetVo get(OrderGetDto orderGetDto) {
        Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, orderGetDto.getOrderNumber()));
        if (Objects.isNull(order)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        assertOrderOwnership(order);
        List<OrderTicketUser> orderTicketUserList = orderTicketUserMapper.selectList(
                Wrappers.lambdaQuery(OrderTicketUser.class)
                        .eq(OrderTicketUser::getOrderNumber, order.getOrderNumber()));
        if (CollectionUtil.isEmpty(orderTicketUserList)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_USER_ORDER_NOT_EXIST);
        }

        OrderGetVo orderGetVo = new OrderGetVo();
        BeanUtil.copyProperties(order, orderGetVo);
        List<OrderTicketInfoVo> orderTicketInfoVoList = new ArrayList<>();
        Map<BigDecimal, List<OrderTicketUser>> orderTicketUserMap =
                orderTicketUserList.stream().collect(Collectors.groupingBy(OrderTicketUser::getOrderPrice));
        orderTicketUserMap.forEach((price, users) -> {
            OrderTicketInfoVo orderTicketInfoVo = new OrderTicketInfoVo();
            String seatInfo = users.stream()
                    .map(OrderTicketUser::getSeatInfo)
                    .filter(StringUtil::isNotEmpty)
                    .collect(Collectors.joining(","));
            if (StringUtil.isEmpty(seatInfo)) {
                seatInfo = "暂无座位信息";
            }
            orderTicketInfoVo.setSeatInfo(seatInfo);
            orderTicketInfoVo.setPrice(users.get(0).getOrderPrice());
            orderTicketInfoVo.setQuantity(users.size());
            orderTicketInfoVo.setRelPrice(users.stream().map(OrderTicketUser::getOrderPrice)
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
            orderTicketInfoVoList.add(orderTicketInfoVo);
        });
        orderGetVo.setOrderTicketInfoVoList(orderTicketInfoVoList);

        UserGetAndTicketUserListDto userDto = new UserGetAndTicketUserListDto();
        userDto.setUserId(order.getUserId());
        ApiResponse<UserGetAndTicketUserListVo> userApiResponse =
                userClient.getUserAndTicketUserList(userDto);
        if (!Objects.equals(userApiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
            throw new TicketFlowFrameException(userApiResponse);
        }
        UserGetAndTicketUserListVo userAndTicketUserListVo =
                Optional.ofNullable(userApiResponse.getData())
                        .orElseThrow(() -> new TicketFlowFrameException(BaseCode.RPC_RESULT_DATA_EMPTY));
        if (Objects.isNull(userAndTicketUserListVo.getUserVo())) {
            throw new TicketFlowFrameException(BaseCode.USER_EMPTY);
        }
        // 用户下单后可能删除了常用观演人；历史订单详情与支付页仍必须可正常查看，
        // 不能因常用观演人表为空而把整笔订单详情打挂。
        List<TicketUserVo> allTicketUsers = CollectionUtil.isEmpty(userAndTicketUserListVo.getTicketUserVoList())
                ? List.of()
                : userAndTicketUserListVo.getTicketUserVoList();
        Map<Long, TicketUserVo> ticketUserVoMap = allTicketUsers
                .stream().collect(Collectors.toMap(TicketUserVo::getId, vo -> vo, (left, right) -> right));
        List<TicketUserVo> filterTicketUserVoList = orderTicketUserList.stream()
                .map(orderTicketUser -> ticketUserVoMap.get(orderTicketUser.getTicketUserId()))
                .filter(Objects::nonNull)
                .toList();
        UserInfoVo userInfoVo = new UserInfoVo();
        BeanUtil.copyProperties(userAndTicketUserListVo.getUserVo(), userInfoVo);
        UserAndTicketUserInfoVo userAndTicketUserInfoVo = new UserAndTicketUserInfoVo();
        userAndTicketUserInfoVo.setUserInfoVo(userInfoVo);
        userAndTicketUserInfoVo.setTicketUserInfoVoList(
                BeanUtil.copyToList(filterTicketUserVoList, TicketUserInfoVo.class));
        orderGetVo.setUserAndTicketUserInfoVo(userAndTicketUserInfoVo);
        return orderGetVo;
    }

    /**
     * 当前用户在指定节目下的订单数量（用于限购判断）；userId 缺省时回退到请求体，均无则抛参数错误。
     *
     * @param dto 用户与节目参数
     * @return 订单数量
     */
    public AccountOrderCountVo accountOrderCount(AccountOrderCountDto dto) {
        AccountOrderCountVo vo = new AccountOrderCountVo();
        vo.setCount(orderMapper.accountOrderCount(resolveCurrentUserId(dto.getUserId()), dto.getProgramId()));
        return vo;
    }

    /**
     * 越权校验：仅在当前线程有 userId（网关/Feign 已注入）时比对；内部无身份调用放行。
     * <p>
     * 不一致时抛 {@code ORDER_NOT_EXIST} 而不是“无权限”：避免调用方用错误码反推订单是否存在。
     * @throws TicketFlowFrameException 当前登录用户与订单归属不一致（{@code ORDER_NOT_EXIST}）
     */
    public void assertOrderOwnership(Order order) {
        String currentUserId = BaseParameterHolder.getParameter(Constant.USER_ID);
        if (StringUtil.isNotEmpty(currentUserId) && !String.valueOf(order.getUserId()).equals(currentUserId)) {
            log.warn("订单归属校验失败, orderNumber={}, currentUserId={}", order.getOrderNumber(), currentUserId);
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
    }

    private Long resolveCurrentUserId(Long fallbackUserId) {
        return RequestIdentity.resolveUserId(fallbackUserId, BaseCode.USER_ID_AND_ORDER_NUMBER_NOT_EXIST);
    }
}