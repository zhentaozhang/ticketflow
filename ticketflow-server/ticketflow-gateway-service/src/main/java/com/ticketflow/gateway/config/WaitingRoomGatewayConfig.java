package com.ticketflow.gateway.config;

import com.ticketflow.security.AdmissionPassSigner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 网关准入通行证验签器配置。
 */
@Configuration
public class WaitingRoomGatewayConfig {

    @Bean
    public AdmissionPassSigner admissionPassSigner(
            @Value("${ticketflow.waiting-room.key-id:v1}") String keyId,
            @Value("${ticketflow.waiting-room.secret:${WAITING_ROOM_PASS_SECRET:ticketflow-dev-waiting-room-secret}}")
            String secret) {
        return new AdmissionPassSigner(keyId, secret);
    }
}
