package com.mtg.mtgwalletbe.repository;

import com.mtg.mtgwalletbe.entity.EmailChangeCancelToken;

import java.time.LocalDateTime;

public interface EmailChangeCancelTokenRepository extends OneTimeTokenRepository<EmailChangeCancelToken> {
    boolean existsByPreviousEmailAndExpiryDateAfter(String previousEmail, LocalDateTime now);

    boolean existsByPreviousEmailAndExpiryDateAfterAndUserIdNot(String previousEmail, LocalDateTime now, Long userId);
}
