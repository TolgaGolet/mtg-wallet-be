package com.mtg.mtgwalletbe.service.dto;

import java.time.Instant;

/** Times as instants: they come from the server's clock, unlike the user's own wall-clock dates. */
public record TrustedDeviceDto(Long id, String userAgent, Instant createdDate, Instant lastUsedAt, boolean current) {
}
