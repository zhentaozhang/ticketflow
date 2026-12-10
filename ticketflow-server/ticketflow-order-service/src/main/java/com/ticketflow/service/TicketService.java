package com.ticketflow.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.dto.TicketVerifyDto;
import com.ticketflow.entity.Order;
import com.ticketflow.entity.OrderTicketUser;
import com.ticketflow.entity.Ticket;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.OrderMapper;
import com.ticketflow.mapper.TicketMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.toolkit.UidGenerator;
import com.ticketflow.util.DateUtils;
import com.ticketflow.vo.TicketVo;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 出票与核销（T3-2）。
 * <p>
 * 票面二维码 = base64url(keyId|ticketNo|orderNumber|HMAC-SHA256(secret, keyId|ticketNo|orderNumber))。
 * 核销端必须先验签再查库，签名不对直接拒绝——这样即使有人构造票号，也伪造不出有效票面。
 * 核销走状态 CAS（1→2），重复扫码按幂等成功返回，不会把一张票核销两次。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TicketService {

    private static final int VERIFY_STATUS_UNUSED = 1;

    private static final int VERIFY_STATUS_USED = 2;

    private static final int VERIFY_STATUS_VOID = 3;

    private final TicketMapper ticketMapper;
    private final OrderMapper orderMapper;
    private final UidGenerator uidGenerator;
    private final MeterRegistry meterRegistry;
    private final TicketSigningKeyProvider signingKeyProvider;

    /**
     * 支付成功后出票。按 (orderNumber, seatId) 去重，重复调用不会重复出票。
     */
    @Transactional(rollbackFor = Exception.class)
    public List<Ticket> issueForPaidOrder(Order order, List<OrderTicketUser> ticketUserList) {
        if (Objects.isNull(order) || Objects.isNull(order.getOrderNumber())
                || ticketUserList == null || ticketUserList.isEmpty()) {
            return List.of();
        }
        List<Ticket> existing = ticketMapper.selectList(Wrappers.lambdaQuery(Ticket.class)
                .eq(Ticket::getOrderNumber, order.getOrderNumber()));
        Set<Long> issuedSeatIds = new HashSet<>();
        existing.forEach(ticket -> issuedSeatIds.add(ticket.getSeatId()));

        List<Ticket> issued = new ArrayList<>();
        for (OrderTicketUser ticketUser : ticketUserList) {
            if (issuedSeatIds.contains(ticketUser.getSeatId())) {
                continue;
            }
            Ticket ticket = new Ticket();
            ticket.setId(uidGenerator.getUid());
            ticket.setTicketNo(uidGenerator.getUid());
            ticket.setOrderNumber(order.getOrderNumber());
            ticket.setUserId(order.getUserId());
            ticket.setProgramId(order.getProgramId());
            ticket.setTicketUserId(ticketUser.getTicketUserId());
            ticket.setSeatId(ticketUser.getSeatId());
            ticket.setTicketCategoryId(ticketUser.getTicketCategoryId());
            ticket.setSeatInfo(ticketUser.getSeatInfo());
            ticket.setQrCode(buildQrCode(ticket.getTicketNo(), order.getOrderNumber()));
            ticket.setVerifyStatus(VERIFY_STATUS_UNUSED);
            try {
                ticketMapper.insert(ticket);
                issued.add(ticket);
            } catch (DuplicateKeyException e) {
                // 并发重复出票：唯一键兜底，视为已出票
                log.info("重复出票跳过 orderNumber : {} seatId : {}", order.getOrderNumber(), ticketUser.getSeatId());
            }
        }
        if (!issued.isEmpty()) {
            BusinessMetrics.increment(meterRegistry, Metrics.TICKET_OPERATE_TOTAL,
                    Metrics.RESULT, "issued");
            log.info("出票完成 orderNumber : {} count : {}", order.getOrderNumber(), issued.size());
        }
        return issued;
    }

    /**
     * 核销：验签 → 查票 → 状态 CAS。已核销的重复扫码按幂等成功返回。
     */
    /**
     * 核销入口。操作人必须来自网关注入身份，不能信任请求体里的 verifyBy。
     */
    public TicketVo verify(TicketVerifyDto ticketVerifyDto, String authenticatedOperator) {
        String decoded = decodeQrCode(ticketVerifyDto.getQrCode());
        String[] parts = decoded.split("\\|");
        if (parts.length != 3 && parts.length != 4) {
            throw new TicketFlowFrameException(BaseCode.TICKET_SIGNATURE_INVALID);
        }
        boolean keyed = parts.length == 4;
        String keyId = keyed ? parts[0] : null;
        Long ticketNo;
        Long orderNumber;
        try {
            ticketNo = Long.valueOf(keyed ? parts[1] : parts[0]);
            orderNumber = Long.valueOf(keyed ? parts[2] : parts[1]);
        } catch (NumberFormatException e) {
            throw new TicketFlowFrameException(BaseCode.TICKET_SIGNATURE_INVALID);
        }
        String signature = keyed ? parts[3] : parts[2];
        boolean signatureValid = keyed
                ? signingKeyProvider.verify(keyId, ticketNo, orderNumber, signature)
                : signingKeyProvider.verifyLegacy(ticketNo, orderNumber, signature);
        if (!signatureValid) {
            BusinessMetrics.increment(meterRegistry, Metrics.TICKET_OPERATE_TOTAL,
                    Metrics.RESULT, "signature_invalid");
            log.warn("TICKET_VERIFY_AUDIT result=signature_invalid ticketNo={} orderNumber={} operator={}",
                    ticketNo, orderNumber, authenticatedOperator);
            throw new TicketFlowFrameException(BaseCode.TICKET_SIGNATURE_INVALID);
        }

        // orderNumber 是分片键：按它查票能直接路由到单张物理表，避免全库广播
        Ticket ticket = ticketMapper.selectOne(Wrappers.lambdaQuery(Ticket.class)
                .eq(Ticket::getOrderNumber, orderNumber)
                .eq(Ticket::getTicketNo, ticketNo));
        if (Objects.isNull(ticket)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_NOT_EXIST);
        }
        if (Objects.equals(ticket.getVerifyStatus(), VERIFY_STATUS_VOID)) {
            log.warn("TICKET_VERIFY_AUDIT result=void ticketNo={} orderNumber={} operator={}",
                    ticketNo, orderNumber, authenticatedOperator);
            throw new TicketFlowFrameException(BaseCode.TICKET_ALREADY_VERIFIED.getCode(), "票已作废");
        }
        if (Objects.equals(ticket.getVerifyStatus(), VERIFY_STATUS_USED)) {
            // 重复扫码：幂等成功，前端可展示"已核销"
            BusinessMetrics.increment(meterRegistry, Metrics.TICKET_OPERATE_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_IDEMPOTENT);
            log.info("TICKET_VERIFY_AUDIT result=idempotent ticketNo={} orderNumber={} operator={}",
                    ticketNo, orderNumber, authenticatedOperator);
            return toVo(ticket);
        }
        int rows = ticketMapper.update(null, Wrappers.lambdaUpdate(Ticket.class)
                .eq(Ticket::getOrderNumber, orderNumber)
                .eq(Ticket::getTicketNo, ticketNo)
                .eq(Ticket::getVerifyStatus, VERIFY_STATUS_UNUSED)
                .set(Ticket::getVerifyStatus, VERIFY_STATUS_USED)
                .set(Ticket::getVerifyTime, DateUtils.now())
                .set(Ticket::getVerifyBy, authenticatedOperator));
        if (rows <= 0) {
            // 并发核销：另一台闸机先成功，按幂等成功返回
            Ticket latest = ticketMapper.selectOne(Wrappers.lambdaQuery(Ticket.class)
                    .eq(Ticket::getOrderNumber, orderNumber)
                    .eq(Ticket::getTicketNo, ticketNo));
            if (Objects.nonNull(latest) && Objects.equals(latest.getVerifyStatus(), VERIFY_STATUS_USED)) {
                log.info("TICKET_VERIFY_AUDIT result=concurrent_idempotent ticketNo={} orderNumber={} operator={}",
                        ticketNo, orderNumber, authenticatedOperator);
                return toVo(latest);
            }
            log.warn("TICKET_VERIFY_AUDIT result=concurrent_rejected ticketNo={} orderNumber={} operator={}",
                    ticketNo, orderNumber, authenticatedOperator);
            throw new TicketFlowFrameException(BaseCode.TICKET_ALREADY_VERIFIED);
        }
        BusinessMetrics.increment(meterRegistry, Metrics.TICKET_OPERATE_TOTAL,
                Metrics.RESULT, Metrics.RESULT_SUCCESS);
        log.info("TICKET_VERIFY_AUDIT result=success ticketNo={} orderNumber={} operator={}",
                ticketNo, orderNumber, authenticatedOperator);
        return toVo(ticketMapper.selectOne(Wrappers.lambdaQuery(Ticket.class)
                .eq(Ticket::getOrderNumber, orderNumber)
                .eq(Ticket::getTicketNo, ticketNo)));
    }

    /**
     * 查询订单下所有票（用户端展示/闸机补票）。
     */
    public List<TicketVo> listByOrder(Long orderNumber) {
        return listByOrder(orderNumber, null);
    }

    /**
     * 查询订单票据。带 userId 时强制校验订单归属，防止仅凭订单号读取有效入场二维码。
     */
    public List<TicketVo> listByOrder(Long orderNumber, Long userId) {
        if (userId != null) {
            Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                    .eq(Order::getOrderNumber, orderNumber));
            if (Objects.isNull(order) || !Objects.equals(order.getUserId(), userId)) {
                throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
            }
        }
        List<Ticket> tickets = ticketMapper.selectList(Wrappers.lambdaQuery(Ticket.class)
                .eq(Ticket::getOrderNumber, orderNumber));
        return tickets.stream().map(this::toVo).toList();
    }

    private String buildQrCode(Long ticketNo, Long orderNumber) {
        String keyId = signingKeyProvider.activeKeyId();
        String payload = keyId + "|" + ticketNo + "|" + orderNumber + "|"
                + signingKeyProvider.sign(keyId, ticketNo, orderNumber);
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    private String decodeQrCode(String qrCode) {
        try {
            return new String(Base64.getUrlDecoder().decode(qrCode), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new TicketFlowFrameException(BaseCode.TICKET_SIGNATURE_INVALID);
        }
    }

    private TicketVo toVo(Ticket ticket) {
        TicketVo vo = new TicketVo();
        vo.setTicketNo(ticket.getTicketNo());
        vo.setOrderNumber(ticket.getOrderNumber());
        vo.setProgramId(ticket.getProgramId());
        vo.setSeatInfo(ticket.getSeatInfo());
        vo.setQrCode(ticket.getQrCode());
        vo.setVerifyStatus(ticket.getVerifyStatus());
        vo.setVerifyTime(ticket.getVerifyTime());
        vo.setVerifyBy(ticket.getVerifyBy());
        return vo;
    }
}
