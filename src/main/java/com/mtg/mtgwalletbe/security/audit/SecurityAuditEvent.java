package com.mtg.mtgwalletbe.security.audit;

public record SecurityAuditEvent(SecurityEventType type, boolean success, Long userId, String ip, String userAgent) {
}
