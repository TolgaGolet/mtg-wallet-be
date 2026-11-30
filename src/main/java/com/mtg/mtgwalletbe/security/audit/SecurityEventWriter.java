package com.mtg.mtgwalletbe.security.audit;

import com.mtg.mtgwalletbe.entity.SecurityEvent;
import com.mtg.mtgwalletbe.repository.SecurityEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * Asynchronous, so a request never holds two connections at once and a failed write can't affect it.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SecurityEventWriter {
    private final SecurityEventRepository repository;

    @Async
    public void write(SecurityAuditEvent event) {
        try {
            repository.save(SecurityEvent.builder()
                    .event(event.type().name())
                    .outcome(event.success() ? "SUCCESS" : "FAILURE")
                    .userId(event.userId())
                    .ip(event.ip())
                    .userAgent(event.userAgent())
                    .build());
        } catch (RuntimeException e) {
            log.error("Could not persist security event {}", event.type(), e);
        }
    }
}
