package com.ticketflow.program.waitingroom;

import com.ticketflow.security.AdmissionPassSigner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 虚拟排队室通行证签发器配置。
 */
@Configuration
public class WaitingRoomConfig {

    @Bean
    public AdmissionPassSigner admissionPassSigner(
            @Value("${ticketflow.waiting-room.key-id:v1}") String keyId,
            @Value("${ticketflow.waiting-room.secret:${WAITING_ROOM_PASS_SECRET:ticketflow-dev-waiting-room-secret}}")
            String secret) {
        return new AdmissionPassSigner(keyId, secret);
    }
}
