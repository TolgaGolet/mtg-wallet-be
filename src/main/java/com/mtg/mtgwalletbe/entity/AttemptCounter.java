package com.mtg.mtgwalletbe.entity;

import jakarta.persistence.Embeddable;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * Counts failed attempts: MAX_FAILURES within WINDOW lock for LOCK. All columns are nullable, because rows older than
 * them have none; Hibernate then loads the whole counter as null, so owners create it in their getter.
 */
@Embeddable
@Getter
@Setter
@ToString
public class AttemptCounter {
    public static final int MAX_FAILURES = 5;
    public static final Duration WINDOW = Duration.ofMinutes(15);
    public static final Duration LOCK = Duration.ofMinutes(15);

    private Integer failures;
    private LocalDateTime failuresSince;
    private LocalDateTime lockedUntil;

    public boolean isLocked() {
        return lockedUntil != null && lockedUntil.isAfter(LocalDateTime.now());
    }

    /** @return true when this failure locked the counter */
    public boolean recordFailure() {
        LocalDateTime now = LocalDateTime.now();
        boolean sameWindow = failures != null && failuresSince != null && failuresSince.isAfter(now.minus(WINDOW));
        failures = sameWindow ? failures + 1 : 1;
        if (!sameWindow) {
            failuresSince = now;
        }
        if (failures < MAX_FAILURES) {
            return false;
        }
        failures = null;
        lockedUntil = now.plus(LOCK);
        return true;
    }

    public void reset() {
        failures = null;
        failuresSince = null;
        lockedUntil = null;
    }
}
