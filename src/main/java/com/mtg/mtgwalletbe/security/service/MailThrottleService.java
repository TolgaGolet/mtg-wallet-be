package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.entity.EmailThrottle;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.repository.EmailThrottleRepository;
import com.mtg.mtgwalletbe.repository.WalletUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * Limits emails anyone can trigger for a user: one per cooldown and MAX_PER_WINDOW per hour, per user and purpose.
 * Notices about an actual change (email, password, 2FA) aren't throttled.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class MailThrottleService {
    public enum Purpose {
        VERIFICATION, EMAIL_CHANGE, PASSWORD_RESET, RECOVERY, ADDRESS_TAKEN,
        // Separate, so cheap login locks can't suppress the two that mean someone has a session or knows the password
        LOGIN_LOCKED(Duration.ofDays(1)), REAUTH_LOCKED(Duration.ofDays(1)), SECOND_FACTOR_LOCKED(Duration.ofDays(1));

        private final Duration cooldown;

        Purpose() {
            this(Duration.ofSeconds(60));
        }

        Purpose(Duration cooldown) {
            this.cooldown = cooldown;
        }
    }

    static final Duration WINDOW = Duration.ofHours(1);
    static final int MAX_PER_WINDOW = 5;

    private final EmailThrottleRepository repository;
    private final WalletUserRepository userRepository;

    /** True (and counted) when the email may be sent now. The user row is locked, so parallel requests can't both pass. */
    public boolean tryAcquire(WalletUser user, Purpose purpose) {
        userRepository.findByIdForUpdate(user.getId());
        LocalDateTime now = LocalDateTime.now();
        EmailThrottle throttle = repository.findByUserIdAndPurpose(user.getId(), purpose.name()).orElse(null);
        if (throttle == null) {
            throttle = new EmailThrottle();
            throttle.setUser(user);
            throttle.setPurpose(purpose.name());
            throttle.setWindowStart(now);
        } else if (throttle.getLastSentAt().plus(purpose.cooldown).isAfter(now)) {
            return false;
        } else if (!throttle.getWindowStart().plus(WINDOW).isAfter(now)) {
            throttle.setWindowStart(now);
            throttle.setSentCount(0);
        } else if (throttle.getSentCount() >= MAX_PER_WINDOW) {
            return false;
        }
        throttle.setLastSentAt(now);
        throttle.setSentCount(throttle.getSentCount() + 1);
        repository.save(throttle);
        return true;
    }
}
