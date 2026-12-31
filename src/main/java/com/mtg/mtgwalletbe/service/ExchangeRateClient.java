package com.mtg.mtgwalletbe.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.mtg.mtgwalletbe.config.ExchangeRateProperties;
import com.mtg.mtgwalletbe.enums.Currency;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Reads the latest rates from Open Exchange Rates (https://docs.openexchangerates.org). Its free plan publishes
 * hourly, always against USD, and allows 1,000 requests a month (see ExchangeRateService for how they are spent).
 */
@Component
public class ExchangeRateClient {
    static final String LATEST_URL = "https://openexchangerates.org/api/latest.json?symbols={symbols}";
    // Short, because a user's request can wait for the answer
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    private static final Pattern APP_ID = Pattern.compile("[\\w-]+");

    private final RestClient restClient;
    private final String appId;

    public record PublishedRates(Map<Currency, BigDecimal> perUsd, Instant publishedAt) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record LatestResponse(String base, Long timestamp, Map<String, BigDecimal> rates) {
    }

    @Autowired
    public ExchangeRateClient(ExchangeRateProperties properties) {
        this(properties, RestClient.builder().requestFactory(requestFactory()));
    }

    ExchangeRateClient(ExchangeRateProperties properties, RestClient.Builder restClientBuilder) {
        this.appId = properties.appId().trim();
        this.restClient = restClientBuilder.build();
    }

    public boolean isConfigured() {
        return StringUtils.hasText(appId);
    }

    /**
     * @throws RuntimeException when the source can't be reached, refuses the request, or answers without a usable
     *                          rate for every {@link Currency} (a partial set is never returned)
     */
    public PublishedRates fetchLatest() {
        // The HTTP client's own error for such a value repeats the whole header, and errors are logged
        if (!APP_ID.matcher(appId).matches()) {
            throw new IllegalStateException("OPEN_EXCHANGE_RATES_APP_ID has a character that no App ID has");
        }
        String symbols = Arrays.stream(Currency.values()).map(Currency::getValue).collect(Collectors.joining(","));
        LatestResponse response = restClient.get()
                .uri(LATEST_URL, symbols)
                // In the header, not the URL: URLs end up in error messages and logs
                .header(HttpHeaders.AUTHORIZATION, "Token " + appId)
                .retrieve()
                .body(LatestResponse.class);
        if (response == null || response.timestamp() == null || response.rates() == null || !Currency.USD.getValue().equals(response.base())) {
            throw new IllegalStateException("Unexpected answer from the exchange rate source");
        }
        Map<Currency, BigDecimal> perUsd = new EnumMap<>(Currency.class);
        for (Currency currency : Currency.values()) {
            BigDecimal rate = currency == Currency.USD ? BigDecimal.ONE : response.rates().get(currency.getValue());
            if (rate == null || rate.signum() <= 0) {
                throw new IllegalStateException("The exchange rate source has no usable rate for " + currency.getValue());
            }
            perUsd.put(currency, rate);
        }
        return new PublishedRates(perUsd, Instant.ofEpochSecond(response.timestamp()));
    }

    private static JdkClientHttpRequestFactory requestFactory() {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
        factory.setReadTimeout(READ_TIMEOUT);
        return factory;
    }
}
