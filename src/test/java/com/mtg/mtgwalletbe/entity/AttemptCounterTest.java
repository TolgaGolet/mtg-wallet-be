package com.mtg.mtgwalletbe.entity;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class AttemptCounterTest {
    private final AttemptCounter counter = new AttemptCounter();

    private void fail(int times) {
        for (int i = 0; i < times; i++) {
            counter.recordFailure();
        }
    }

    @Test
    void onlyTheFifthFailureLocks() {
        fail(4);
        assertThat(counter.isLocked()).isFalse();
        assertThat(counter.recordFailure()).isTrue();
        assertThat(counter.isLocked()).isTrue();
    }

    @Test
    void failuresOutsideTheWindowStartOver() {
        fail(4);
        counter.setFailuresSince(LocalDateTime.now().minusMinutes(16));
        assertThat(counter.recordFailure()).isFalse();
        assertThat(counter.getFailures()).isEqualTo(1);
    }

    @Test
    void afterTheLockItTakesFiveMore() {
        fail(5);
        counter.setLockedUntil(LocalDateTime.now().minusSeconds(1));
        assertThat(counter.isLocked()).isFalse();
        fail(4);
        assertThat(counter.isLocked()).isFalse();
    }

    @Test
    void resetClearsEverything() {
        fail(5);
        counter.reset();
        assertThat(counter.isLocked()).isFalse();
        assertThat(counter.getFailures()).isNull();
    }
}
