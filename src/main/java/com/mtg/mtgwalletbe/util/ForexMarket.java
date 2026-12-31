package com.mtg.mtgwalletbe.util;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * The weekly hours of the currency market: closed from Friday 17:00 to Sunday 17:00 in New York, when rates don't
 * move. Public holidays aren't modelled.
 */
public final class ForexMarket {
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final LocalDateTime SOME_WEEKS_OPENING = LocalDateTime.of(2023, 1, 1, 17, 0); // a Sunday in New York
    private static final Duration OPEN_PER_WEEK = Duration.ofDays(5);

    private ForexMarket() {
    }

    /** The time between two instants without the weekends in it; zero when {@code to} isn't after {@code from}. */
    public static Duration openTimeBetween(Instant from, Instant to) {
        return to.isAfter(from) ? openTimeUntil(to).minus(openTimeUntil(from)) : Duration.ZERO;
    }

    // Local time is safe here: New York changes its clocks on Sunday at 2:00, while the market is closed
    private static Duration openTimeUntil(Instant instant) {
        Duration sinceOpening = Duration.between(SOME_WEEKS_OPENING, LocalDateTime.ofInstant(instant, NEW_YORK));
        long weeks = Math.floorDiv(sinceOpening.toSeconds(), Duration.ofDays(7).toSeconds());
        Duration intoWeek = sinceOpening.minusDays(7 * weeks);
        return OPEN_PER_WEEK.multipliedBy(weeks).plus(intoWeek.compareTo(OPEN_PER_WEEK) < 0 ? intoWeek : OPEN_PER_WEEK);
    }
}
