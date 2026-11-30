package com.mtg.mtgwalletbe.security.audit;

import com.mtg.mtgwalletbe.util.ClientRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * Publishes security events. IP and user agent are read here, on the request thread; the row is written
 * asynchronously once the transaction ends (SecurityAuditListener).
 */
@Service
@RequiredArgsConstructor
public class SecurityAuditService {
    private final ApplicationEventPublisher eventPublisher;

    public void success(SecurityEventType type, Long userId) {
        publish(type, true, userId);
    }

    public void failure(SecurityEventType type, Long userId) {
        publish(type, false, userId);
    }

    private void publish(SecurityEventType type, boolean success, Long userId) {
        eventPublisher.publishEvent(new SecurityAuditEvent(type, success, userId, ClientRequest.ip(), ClientRequest.userAgent()));
    }
}
