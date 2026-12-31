package com.mtg.mtgwalletbe.util;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;

/**
 * The weekly hours of the currency market: closed from Friday 17:00 to Sunday 17:00 in New York, when rates don't
 * move. Public holidays aren't modelled.
 */
public final class ForexMarket {
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final LocalTime WEEK_ENDS_AND_STARTS_AT = LocalTime.of(17, 0);

    private ForexMarket() {
    }

    /** The time between two instants without the weekends in it; zero when {@code to} isn't after {@code from}. */
    public static Duration openTimeBetween(Instant from, Instant to) {
        if (!to.isAfter(from)) {
            return Duration.ZERO;
        }
        Duration open = Duration.between(from, to);
        ZonedDateTime closes = from.atZone(NEW_YORK)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.FRIDAY))
                .with(WEEK_ENDS_AND_STARTS_AT);
        while (closes.toInstant().isBefore(to)) {
            Instant closedFrom = later(closes.toInstant(), from);
            Instant closedTo = earlier(closes.plusDays(2).toInstant(), to);
            if (closedTo.isAfter(closedFrom)) {
                open = open.minus(Duration.between(closedFrom, closedTo));
            }
            closes = closes.plusWeeks(1);
        }
        return open;
    }

    private static Instant later(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    private static Instant earlier(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }
}
