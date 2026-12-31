package com.mtg.mtgwalletbe.util;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

// November 2026: New York is UTC-5, so the market closes Friday 22:00 UTC and opens Sunday 22:00 UTC
class ForexMarketTest {

    @ParameterizedTest(name = "{0} to {1}: {2}")
    @CsvSource({
            "2026-11-10T09:00:00Z, 2026-11-10T11:30:00Z, PT2H30M", // within a Tuesday
            "2026-11-13T21:00:00Z, 2026-11-14T12:00:00Z, PT1H",    // Friday evening to Saturday: only the last open hour
            "2026-11-13T21:00:00Z, 2026-11-15T23:00:00Z, PT2H",    // over the whole weekend
            "2026-11-14T10:00:00Z, 2026-11-15T10:00:00Z, PT0S",    // within the weekend
            "2026-11-14T10:00:00Z, 2026-11-16T01:00:00Z, PT3H",    // from the weekend into Monday
            "2026-11-10T09:00:00Z, 2026-11-24T09:00:00Z, PT240H",  // two weeks: ten open days
            "2026-07-10T20:00:00Z, 2026-07-11T12:00:00Z, PT1H",    // summer: New York is UTC-4, closing 21:00 UTC
            "2026-11-10T09:00:00Z, 2026-11-10T08:00:00Z, PT0S"     // backwards (clock skew)
    })
    void openTimeBetween_leavesOutWeekends(Instant from, Instant to, Duration expected) {
        assertThat(ForexMarket.openTimeBetween(from, to)).isEqualTo(expected);
    }
}
