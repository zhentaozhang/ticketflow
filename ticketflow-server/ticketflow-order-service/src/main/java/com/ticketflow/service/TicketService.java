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
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 出票与核销（T3-2）。
 * <p>
 * 票面二维码 = base64url(ticketNo|orderNumber|HMAC-SHA256(secret, ticketNo|orderNumber))。
 * 核销端必须先验签再查库，签名不对直接拒绝——这样即使有人构造票号，也伪造不出有效票面。
 * 核销走状态 CAS（1→2），重复扫码按幂等成功返回，不会把一张票核销两次。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TicketService {

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private static final int VERIFY_STATUS_UNUSED = 1;

    private static final int VERIFY_STATUS_USED = 2;

    private static final int VERIFY_STATUS_VOID = 3;

    private final TicketMapper ticketMapper;
    private final OrderMapper orderMapper;
    private final UidGenerator uidGenerator;
    private final MeterRegistry meterRegistry;

    @Value("${ticketflow.ticket.hmac-secret:ticketflow-dev-secret-change-me}")
    private String hmacSecret;

    @PostConstruct
    void warnDefaultSecret() {
        if ("ticketflow-dev-secret-change-me".equals(hmacSecret)) {
            log.warn("票面 HMAC 使用默认密钥，生产环境必须通过 ticketflow.ticket.hmac-secret 覆盖");
        }
    }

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
    public TicketVo verify(TicketVerifyDto ticketVerifyDto) {
        String decoded = decodeQrCode(ticketVerifyDto.getQrCode());
        String[] parts = decoded.split("\\|");
        if (parts.length != 3) {
            throw new TicketFlowFrameException(BaseCode.TICKET_SIGNATURE_INVALID);
        }
        Long ticketNo;
        Long orderNumber;
        try {
            ticketNo = Long.valueOf(parts[0]);
            orderNumber = Long.valueOf(parts[1]);
        } catch (NumberFormatException e) {
            throw new TicketFlowFrameException(BaseCode.TICKET_SIGNATURE_INVALID);
        }
        String expected = sign(ticketNo, orderNumber);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                parts[2].getBytes(StandardCharsets.UTF_8))) {
            BusinessMetrics.increment(meterRegistry, Metrics.TICKET_OPERATE_TOTAL,
                    Metrics.RESULT, "signature_invalid");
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
            throw new TicketFlowFrameException(BaseCode.TICKET_ALREADY_VERIFIED.getCode(), "票已作废");
        }
        if (Objects.equals(ticket.getVerifyStatus(), VERIFY_STATUS_USED)) {
            // 重复扫码：幂等成功，前端可展示"已核销"
            BusinessMetrics.increment(meterRegistry, Metrics.TICKET_OPERATE_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_IDEMPOTENT);
            return toVo(ticket);
        }
        int rows = ticketMapper.update(null, Wrappers.lambdaUpdate(Ticket.class)
                .eq(Ticket::getOrderNumber, orderNumber)
                .eq(Ticket::getTicketNo, ticketNo)
                .eq(Ticket::getVerifyStatus, VERIFY_STATUS_UNUSED)
                .set(Ticket::getVerifyStatus, VERIFY_STATUS_USED)
                .set(Ticket::getVerifyTime, DateUtils.now())
                .set(Ticket::getVerifyBy, ticketVerifyDto.getVerifyBy()));
        if (rows <= 0) {
            // 并发核销：另一台闸机先成功，按幂等成功返回
            Ticket latest = ticketMapper.selectOne(Wrappers.lambdaQuery(Ticket.class)
                    .eq(Ticket::getOrderNumber, orderNumber)
                    .eq(Ticket::getTicketNo, ticketNo));
            if (Objects.nonNull(latest) && Objects.equals(latest.getVerifyStatus(), VERIFY_STATUS_USED)) {
                return toVo(latest);
            }
            throw new TicketFlowFrameException(BaseCode.TICKET_ALREADY_VERIFIED);
        }
        BusinessMetrics.increment(meterRegistry, Metrics.TICKET_OPERATE_TOTAL,
                Metrics.RESULT, Metrics.RESULT_SUCCESS);
        return toVo(ticketMapper.selectOne(Wrappers.lambdaQuery(Ticket.class)
                .eq(Ticket::getOrderNumber, orderNumber)
                .eq(Ticket::getTicketNo, ticketNo)));
    }

    /**
     * 查询订单下所有票（用户端展示/闸机补票）。
     */
    public List<TicketVo> listByOrder(Long orderNumber) {
        List<Ticket> tickets = ticketMapper.selectList(Wrappers.lambdaQuery(Ticket.class)
                .eq(Ticket::getOrderNumber, orderNumber));
        return tickets.stream().map(this::toVo).toList();
    }

    private String buildQrCode(Long ticketNo, Long orderNumber) {
        String payload = ticketNo + "|" + orderNumber + "|" + sign(ticketNo, orderNumber);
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

    private String sign(Long ticketNo, Long orderNumber) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(hmacSecret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            byte[] digest = mac.doFinal((ticketNo + "|" + orderNumber).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            log.error("票面签名失败 ticketNo : {}", ticketNo, e);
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
