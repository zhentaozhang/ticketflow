package com.ticketflow.service;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollectionUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.client.UserClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.constant.Constant;
import com.ticketflow.dto.AccountOrderCountDto;
import com.ticketflow.dto.OrderGetDto;
import com.ticketflow.dto.OrderListDto;
import com.ticketflow.dto.UserGetAndTicketUserListDto;
import com.ticketflow.entity.Order;
import com.ticketflow.entity.OrderTicketUser;
import com.ticketflow.entity.OrderTicketUserAggregate;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.OrderMapper;
import com.ticketflow.mapper.OrderTicketUserMapper;
import com.ticketflow.threadlocal.BaseParameterHolder;
import com.ticketflow.threadlocal.RequestIdentity;
import com.ticketflow.util.StringUtil;
import com.ticketflow.vo.AccountOrderCountVo;
import com.ticketflow.vo.OrderGetVo;
import com.ticketflow.vo.OrderListVo;
import com.ticketflow.vo.OrderTicketInfoVo;
import com.ticketflow.vo.TicketUserInfoVo;
import com.ticketflow.vo.TicketUserVo;
import com.ticketflow.vo.UserAndTicketUserInfoVo;
import com.ticketflow.vo.UserGetAndTicketUserListVo;
import com.ticketflow.vo.UserInfoVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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

    public List<OrderListVo> selectList(OrderListDto orderListDto) {
        Long queryUserId = resolveCurrentUserId(orderListDto.getUserId());
        int page = Objects.isNull(orderListDto.getPage()) || orderListDto.getPage() < 1
                ? 1 : orderListDto.getPage();
        int size = Objects.isNull(orderListDto.getSize()) || orderListDto.getSize() < 1
                ? ORDER_LIST_DEFAULT_PAGE_SIZE
                : Math.min(orderListDto.getSize(), ORDER_LIST_MAX_PAGE_SIZE);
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
        if (CollectionUtil.isEmpty(userAndTicketUserListVo.getTicketUserVoList())) {
            throw new TicketFlowFrameException(BaseCode.TICKET_USER_EMPTY);
        }
        Map<Long, TicketUserVo> ticketUserVoMap = userAndTicketUserListVo.getTicketUserVoList()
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

    public AccountOrderCountVo accountOrderCount(AccountOrderCountDto dto) {
        AccountOrderCountVo vo = new AccountOrderCountVo();
        vo.setCount(orderMapper.accountOrderCount(resolveCurrentUserId(dto.getUserId()), dto.getProgramId()));
        return vo;
    }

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
