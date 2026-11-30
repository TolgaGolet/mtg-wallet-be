package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.repository.EmailChangeCancelTokenRepository;
import com.mtg.mtgwalletbe.repository.WalletUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * An address is taken while an account uses it, or while its owner can still undo a change away from it.
 */
@Component
@RequiredArgsConstructor
public class EmailAvailability {
    private final WalletUserRepository userRepository;
    private final EmailChangeCancelTokenRepository cancelTokenRepository;

    public boolean isTaken(String email) {
        return userRepository.existsByEmail(email)
                || cancelTokenRepository.existsByPreviousEmailAndExpiryDateAfter(email, LocalDateTime.now());
    }

    /** The same, for an existing user: their own address and their own undo don't count. */
    public boolean isTakenByOther(String email, Long userId) {
        return userRepository.findByEmail(email).filter(owner -> !owner.getId().equals(userId)).isPresent()
                || cancelTokenRepository.existsByPreviousEmailAndExpiryDateAfterAndUserIdNot(email, LocalDateTime.now(), userId);
    }
}
