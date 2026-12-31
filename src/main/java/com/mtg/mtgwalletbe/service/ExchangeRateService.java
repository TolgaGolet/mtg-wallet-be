package com.mtg.mtgwalletbe.service;

import com.mtg.mtgwalletbe.config.ExchangeRateProperties;
import com.mtg.mtgwalletbe.entity.ExchangeRate;
import com.mtg.mtgwalletbe.enums.Currency;
import com.mtg.mtgwalletbe.repository.ExchangeRateRepository;
import com.mtg.mtgwalletbe.repository.ExchangeRateRepository.SavedRate;
import com.mtg.mtgwalletbe.util.ForexMarket;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Keeps the latest exchange rates in the database, so they survive restarts and a source that is down.
 * They are refreshed hourly, at startup (the hosting plan stops an idle server, which misses the hourly run), and when
 * a request finds them outdated. All three together fetch each hour's rates at most once, and none while the
 * currency market is closed (see isDue): about 560 requests in the busiest month of the free plan's 1,000. Failures can
 * add one more try per hour.
 */
@Slf4j
@Service
public class ExchangeRateService {
    // The source publishes a minute or two past each hour; the hourly run (at :05) comes after this
    private static final Duration PUBLISHED_PAST_THE_HOUR = Duration.ofMinutes(3);
    static final Duration RETRY_AFTER_FAILURE = Duration.ofMinutes(15);
    // How long a request waits for a refresh that another thread runs, e.g. the one at startup after the server slept
    private static final Duration WAIT_FOR_RUNNING_REFRESH = Duration.ofSeconds(3);

    private final ExchangeRateRepository repository;
    private final ExchangeRateClient client;
    private final Duration maxAge;
    private final Clock clock;
    private final ReentrantLock refreshing = new ReentrantLock();
    // Both guarded by refreshing
    private Instant failedAt = Instant.MIN;
    private Instant retryAt = Instant.MIN;

    @Autowired
    public ExchangeRateService(ExchangeRateRepository repository, ExchangeRateClient client, ExchangeRateProperties properties) {
        this(repository, client, properties, Clock.systemUTC());
    }

    ExchangeRateService(ExchangeRateRepository repository, ExchangeRateClient client, ExchangeRateProperties properties, Clock clock) {
        this.repository = repository;
        this.client = client;
        this.maxAge = properties.maxAge();
        this.clock = clock;
    }

    /**
     * The saved rates, refreshed first when they are missing or outdated and a refresh is due. Never throws because of
     * the source: it falls back to the saved rates (marked outdated), or empty when none were ever saved.
     * Don't call it inside a read-only transaction, which would swallow the refresh.
     */
    public Optional<ExchangeRates> getLatest() {
        Optional<ExchangeRates> saved = load();
        if (saved.isPresent() && !saved.get().outdated()) {
            return saved;
        }
        refreshIfDue(WAIT_FOR_RUNNING_REFRESH);
        return load(); // read again in any case: another thread may just have saved new rates
    }

    @Async
    @EventListener(ApplicationReadyEvent.class)
    public void refreshAtStartup() {
        if (!client.isConfigured()) {
            log.warn("OPEN_EXCHANGE_RATES_APP_ID is not set: exchange rates are not fetched");
        }
        refreshIfDue(Duration.ZERO);
    }

    @Scheduled(cron = "0 5 * * * *")
    public void refreshHourly() {
        refreshIfDue(Duration.ZERO);
    }

    /** One refresh at a time: a caller that finds one running waits for it up to {@code maxWait}. */
    private void refreshIfDue(Duration maxWait) {
        if (!client.isConfigured() || !lock(maxWait)) {
            return;
        }
        Instant now = clock.instant();
        try {
            if (now.isBefore(retryAt)) {
                return;
            }
            List<ExchangeRate> saved = repository.findAll();
            if (saved.size() == Currency.values().length
                    && saved.stream().noneMatch(rate -> isDue(rate.getFetchedAt(), now))) {
                return;
            }
            save(saved, client.fetchLatest(), now);
        } catch (RuntimeException e) {
            retryAt = retryAfterFailure(now);
            failedAt = now;
            log.error("Could not refresh the exchange rates, keeping the saved ones: {}", e.toString());
        } finally {
            refreshing.unlock();
        }
    }

    /**
     * Whether the source has newer rates than those fetched then: it published since, and the market was open in between.
     * So the first run after the market closes on Friday still gets the closing rates, and the next is on Sunday.
     */
    private static boolean isDue(Instant fetchedAt, Instant now) {
        return ForexMarket.openTimeBetween(lastPublication(fetchedAt), lastPublication(now)).isPositive();
    }

    /** One early retry per hour, because a failed request may count toward the monthly limit too. */
    private Instant retryAfterFailure(Instant now) {
        Instant nextPublication = lastPublication(now).plus(Duration.ofHours(1));
        Instant early = now.plus(RETRY_AFTER_FAILURE);
        boolean failedThisHour = !failedAt.isBefore(lastPublication(now));
        return failedThisHour || early.isAfter(nextPublication) ? nextPublication : early;
    }

    private static Instant lastPublication(Instant now) {
        return now.minus(PUBLISHED_PAST_THE_HOUR).truncatedTo(ChronoUnit.HOURS).plus(PUBLISHED_PAST_THE_HOUR);
    }

    private boolean lock(Duration maxWait) {
        try {
            return refreshing.tryLock(maxWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void save(List<ExchangeRate> saved, ExchangeRateClient.PublishedRates published, Instant now) {
        Map<Currency, ExchangeRate> rows = saved.stream().collect(Collectors.toMap(ExchangeRate::getCurrency, Function.identity()));
        repository.saveAll(published.perUsd().entrySet().stream().map(rate -> {
            ExchangeRate row = rows.getOrDefault(rate.getKey(), ExchangeRate.builder().currency(rate.getKey()).build());
            row.setPerUsd(rate.getValue());
            row.setPublishedAt(published.publishedAt());
            row.setFetchedAt(now);
            return row;
        }).toList());
    }

    private Optional<ExchangeRates> load() {
        List<SavedRate> rows = repository.findSavedRates();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Map<Currency, BigDecimal> perUsd = new EnumMap<>(Currency.class);
        rows.forEach(row -> perUsd.put(row.currency(), row.perUsd()));
        Instant publishedAt = rows.stream().map(SavedRate::publishedAt).min(Comparator.naturalOrder()).orElseThrow();
        boolean outdated = ForexMarket.openTimeBetween(publishedAt, clock.instant()).compareTo(maxAge) > 0;
        return Optional.of(new ExchangeRates(perUsd, publishedAt, outdated));
    }
}
