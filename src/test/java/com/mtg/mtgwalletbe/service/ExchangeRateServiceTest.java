package com.mtg.mtgwalletbe.service;

import com.mtg.mtgwalletbe.config.ExchangeRateProperties;
import com.mtg.mtgwalletbe.entity.ExchangeRate;
import com.mtg.mtgwalletbe.enums.Currency;
import com.mtg.mtgwalletbe.repository.ExchangeRateRepository;
import com.mtg.mtgwalletbe.repository.ExchangeRateRepository.SavedRate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT) // the shared repository and client setup isn't used by every test
class ExchangeRateServiceTest {
    private static final Map<Currency, BigDecimal> PER_USD =
            Map.of(Currency.USD, BigDecimal.ONE, Currency.TRY, new BigDecimal("40"), Currency.EUR, new BigDecimal("0.8"));
    private static final Instant TUESDAY_NOON = Instant.parse("2026-11-10T12:00:00Z");

    @Mock private ExchangeRateRepository repository;
    @Mock private ExchangeRateClient client;

    private final List<ExchangeRate> table = new CopyOnWriteArrayList<>(); // some tests refresh on another thread
    private Instant now = TUESDAY_NOON;
    private ExchangeRateService service;

    @BeforeEach
    void setUp() {
        when(client.isConfigured()).thenReturn(true);
        when(repository.findAll()).thenAnswer(call -> new ArrayList<>(table));
        when(repository.findSavedRates()).thenAnswer(call -> table.stream()
                .map(row -> new SavedRate(row.getCurrency(), row.getPerUsd(), row.getPublishedAt())).toList());
        when(repository.saveAll(any())).thenAnswer(call -> {
            Iterable<ExchangeRate> rows = call.getArgument(0);
            rows.forEach(row -> {
                table.removeIf(old -> old.getCurrency() == row.getCurrency());
                table.add(row);
            });
            return null;
        });
        service = service(Duration.ofHours(3));
    }

    private ExchangeRateService service(Duration maxAge) {
        Clock clock = ((InstantSource) () -> now).withZone(ZoneOffset.UTC); // follows "now" as tests move it
        return new ExchangeRateService(repository, client, new ExchangeRateProperties("made-up", maxAge), clock);
    }

    private void saved(Instant publishedAt, Instant fetchedAt) {
        table.clear();
        Arrays.stream(Currency.values()).forEach(currency -> table.add(ExchangeRate.builder().currency(currency)
                .perUsd(BigDecimal.TWO).publishedAt(publishedAt).fetchedAt(fetchedAt).build()));
    }

    private void published(Instant publishedAt) {
        when(client.fetchLatest()).thenReturn(new ExchangeRateClient.PublishedRates(
                PER_USD, publishedAt));
    }

    @Test
    void freshRates_areReadFromTheDatabase_withoutAskingTheSource() {
        saved(now.minus(Duration.ofHours(2)), now.minus(Duration.ofHours(2)));

        ExchangeRates rates = service.getLatest().orElseThrow();

        assertThat(rates.outdated()).isFalse();
        assertThat(rates.publishedAt()).isEqualTo(now.minus(Duration.ofHours(2)));
        verify(client, never()).fetchLatest();
    }

    @Test
    void outdatedRates_areRefreshedFirst() {
        saved(now.minus(Duration.ofHours(4)), now.minus(Duration.ofHours(4)));
        published(now);

        ExchangeRates rates = service.getLatest().orElseThrow();

        assertThat(rates.outdated()).isFalse();
        assertThat(rates.perUsd().get(Currency.TRY)).isEqualByComparingTo("40");
        assertThat(table).hasSize(3).allSatisfy(row -> assertThat(row.getFetchedAt()).isEqualTo(now));
    }

    @Test
    void sourceDown_keepsTheOldRates_markedOutdated_andWaitsBeforeTryingAgain() {
        saved(now.minus(Duration.ofHours(4)), now.minus(Duration.ofHours(4)));
        when(client.fetchLatest()).thenThrow(new IllegalStateException("down"));

        assertThat(service.getLatest().orElseThrow().outdated()).isTrue();
        assertThat(service.getLatest().orElseThrow().outdated()).isTrue();
        verify(client, times(1)).fetchLatest();

        now = now.plus(ExchangeRateService.RETRY_AFTER_FAILURE);
        service.getLatest();
        verify(client, times(2)).fetchLatest();
    }

    // A failed request may count toward the monthly limit, so a source that keeps failing gets two per hour at most
    @Test
    void aSourceThatKeepsFailing_isAskedTwicePerHour() {
        when(client.fetchLatest()).thenThrow(new IllegalStateException("down"));

        for (now = Instant.parse("2026-11-10T12:05:00Z"); now.isBefore(Instant.parse("2026-11-10T15:03:00Z")); now = now.plus(Duration.ofMinutes(1))) {
            service.getLatest();
        }

        verify(client, times(6)).fetchLatest();
    }

    // The early retry must not hold up the next hourly run
    @Test
    void aFailureLateInTheHour_doesNotSkipTheNextHourlyRun() {
        saved(now.minus(Duration.ofHours(1)), now.minus(Duration.ofHours(1)));
        when(client.fetchLatest()).thenThrow(new IllegalStateException("down"));

        now = Instant.parse("2026-11-10T12:55:00Z");
        service.refreshAtStartup();
        now = Instant.parse("2026-11-10T13:05:00Z");
        service.refreshHourly();

        verify(client, times(2)).fetchLatest();
    }

    @Test
    void neverFetched_andSourceDown_isEmpty() {
        when(client.fetchLatest()).thenThrow(new IllegalStateException("down"));

        assertThat(service.getLatest()).isEmpty();
    }

    // A source stuck on old rates must not cost one request per Home load
    @Test
    void sourceStuckOnOldRates_isAskedOncePerInterval() {
        published(now.minus(Duration.ofHours(10)));

        assertThat(service.getLatest().orElseThrow().outdated()).isTrue();
        service.getLatest();
        service.refreshHourly();

        verify(client, times(1)).fetchLatest();
    }

    // Also right after a refresh at another minute (startup or a request)
    @Test
    void hourlyRun_isDueEveryHour_andOnlyOncePerHour() {
        Instant tenToEleven = Instant.parse("2026-11-10T10:50:00Z");
        saved(tenToEleven, tenToEleven);
        published(tenToEleven);

        now = Instant.parse("2026-11-10T11:05:00Z");
        service.refreshHourly();
        verify(client, times(1)).fetchLatest();

        now = Instant.parse("2026-11-10T11:59:00Z");
        service.refreshAtStartup();
        verify(client, times(1)).fetchLatest();

        now = Instant.parse("2026-11-10T12:05:00Z");
        service.refreshHourly();
        verify(client, times(2)).fetchLatest();
    }

    // The market closes Friday 22:00 UTC and opens Sunday 22:00 UTC
    @Test
    void whileTheMarketIsClosed_onlyTheClosingRatesAreFetched() {
        Instant fridayEvening = Instant.parse("2026-11-13T21:05:00Z");
        saved(fridayEvening, fridayEvening);
        published(fridayEvening);

        now = Instant.parse("2026-11-13T22:05:00Z");
        service.refreshHourly();
        verify(client, times(1)).fetchLatest();

        for (now = Instant.parse("2026-11-13T23:05:00Z"); now.isBefore(Instant.parse("2026-11-15T22:00:00Z")); now = now.plus(Duration.ofHours(1))) {
            service.refreshHourly();
        }
        verify(client, times(1)).fetchLatest();

        now = Instant.parse("2026-11-15T22:05:00Z");
        service.refreshHourly();
        verify(client, times(2)).fetchLatest();
    }

    // Fetched just after the close, but before the source published the closing rates
    @Test
    void aFetchBetweenTheCloseAndTheClosingRates_doesNotReplaceThem() {
        Instant justClosed = Instant.parse("2026-11-13T22:01:00Z");
        saved(Instant.parse("2026-11-13T21:00:00Z"), justClosed);
        published(Instant.parse("2026-11-13T22:00:00Z"));

        now = Instant.parse("2026-11-13T22:05:00Z");
        service.refreshHourly();

        verify(client, times(1)).fetchLatest();
    }

    // A server that slept through Friday's close catches up on the weekend, once
    @Test
    void aServerThatWakesOnTheWeekend_fetchesOnce() {
        Instant fridayNoon = Instant.parse("2026-11-13T12:00:00Z");
        saved(fridayNoon, fridayNoon);
        published(Instant.parse("2026-11-13T22:00:00Z"));

        now = Instant.parse("2026-11-14T10:00:00Z");
        service.refreshAtStartup();
        now = Instant.parse("2026-11-15T10:00:00Z");
        assertThat(service.getLatest().orElseThrow().outdated()).isFalse();

        verify(client, times(1)).fetchLatest();
    }

    // Every 5 minutes a request and every 7 hours a restart, on top of the hourly run, in months with the most open hours
    @ParameterizedTest
    @ValueSource(strings = {"2026-12-01T00:00:00Z", "2027-03-01T00:00:00Z"})
    void aBusyMonth_withRestarts_staysWellWithinTheFreePlan(String monthStart) {
        AtomicInteger requests = new AtomicInteger();
        when(client.fetchLatest()).thenAnswer(call -> {
            requests.incrementAndGet();
            return new ExchangeRateClient.PublishedRates(PER_USD, now.minus(Duration.ofDays(1))); // stuck, so every request asks
        });
        Instant start = Instant.parse(monthStart);
        for (now = start; now.isBefore(start.plus(Duration.ofDays(31))); now = now.plus(Duration.ofMinutes(5))) {
            long minute = Duration.between(start, now).toMinutes();
            if (minute % (7 * 60) == 0) {
                service = service(Duration.ofHours(3));
                service.refreshAtStartup();
            }
            if (minute % 60 == 5) {
                service.refreshHourly();
            }
            service.getLatest();
        }

        assertThat(requests.get()).isBetween(500, 570);
    }

    @Test
    void maxAge_isTheConfiguredValue() {
        saved(now.minus(Duration.ofHours(4)), now);

        assertThat(service.getLatest().orElseThrow().outdated()).isTrue();
        assertThat(service(Duration.ofHours(6)).getLatest().orElseThrow().outdated()).isFalse();
    }

    @Test
    void exactlyMaxAge_isNotOutdated() {
        saved(now.minus(Duration.ofHours(3)), now);
        assertThat(service.getLatest().orElseThrow().outdated()).isFalse();

        saved(now.minus(Duration.ofHours(3)).minusSeconds(1), now);
        assertThat(service.getLatest().orElseThrow().outdated()).isTrue();
    }

    // The market closes Friday 22:00 UTC: Friday's last rates stay current all weekend
    @Test
    void weekend_doesNotOutdateFridaysLastRates_butOlderOnesStayOutdated() {
        now = Instant.parse("2026-11-15T12:00:00Z"); // Sunday
        saved(Instant.parse("2026-11-13T21:00:00Z"), now);
        assertThat(service.getLatest().orElseThrow().outdated()).isFalse();

        saved(Instant.parse("2026-11-13T12:00:00Z"), now);
        assertThat(service.getLatest().orElseThrow().outdated()).isTrue();
    }

    @Test
    void aCurrencyWithoutARow_makesARefreshDue() {
        saved(now, now);
        table.removeIf(row -> row.getCurrency() == Currency.EUR);
        published(now);

        service.refreshHourly();

        assertThat(table).extracting(ExchangeRate::getCurrency).containsExactlyInAnyOrder(Currency.values());
    }

    @Test
    void withoutAnAppId_nothingIsFetched() {
        when(client.isConfigured()).thenReturn(false);

        service.refreshAtStartup();
        service.refreshHourly();

        assertThat(service.getLatest()).isEmpty();
        verify(client, never()).fetchLatest();
    }

    @Test
    void whileOneRefreshHangs_othersAnswerWithTheSavedRates() throws Exception {
        saved(now.minus(Duration.ofHours(4)), now.minus(Duration.ofHours(4)));
        CountDownLatch fetching = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(client.fetchLatest()).thenAnswer(call -> {
            fetching.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            throw new IllegalStateException("down");
        });
        CompletableFuture<Void> refresh = CompletableFuture.runAsync(service::refreshHourly);
        assertThat(fetching.await(10, TimeUnit.SECONDS)).isTrue();

        assertThat(service.getLatest().orElseThrow().outdated()).isTrue();

        release.countDown();
        refresh.get(10, TimeUnit.SECONDS);
        verify(client, times(1)).fetchLatest();
    }

    // The request that wakes a sleeping server arrives while the refresh at startup still runs
    @Test
    void aRequestDuringARefresh_waitsForItsRates_insteadOfWarning() throws Exception {
        saved(now.minus(Duration.ofHours(4)), now.minus(Duration.ofHours(4)));
        CountDownLatch fetching = new CountDownLatch(1);
        when(client.fetchLatest()).thenAnswer(call -> {
            fetching.countDown();
            Thread.sleep(300); // long enough for the request below to find the refresh running
            return new ExchangeRateClient.PublishedRates(PER_USD, now);
        });
        CompletableFuture<Void> refresh = CompletableFuture.runAsync(service::refreshAtStartup);
        assertThat(fetching.await(10, TimeUnit.SECONDS)).isTrue();

        ExchangeRates rates = service.getLatest().orElseThrow();

        assertThat(rates.outdated()).isFalse();
        assertThat(rates.perUsd().get(Currency.TRY)).isEqualByComparingTo("40");
        refresh.get(10, TimeUnit.SECONDS);
        verify(client, times(1)).fetchLatest();
    }

    // The other thread's refresh ends between this request's first read and its own refresh
    @Test
    void aRefreshThatJustEnded_isSeen_evenWhenNoneIsDueAnymore() {
        saved(now.minus(Duration.ofHours(4)), now.minus(Duration.ofHours(4)));
        when(repository.findAll()).thenAnswer(call -> {
            saved(now, now);
            return new ArrayList<>(table);
        });

        assertThat(service.getLatest().orElseThrow().outdated()).isFalse();
        verify(client, never()).fetchLatest();
    }
}
