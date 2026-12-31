package com.mtg.mtgwalletbe.service;

import com.mtg.mtgwalletbe.config.ExchangeRateProperties;
import com.mtg.mtgwalletbe.enums.Currency;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ExchangeRateClientTest {
    private static final String APP_ID = "made-up-app-id";

    private MockRestServiceServer server;
    private ExchangeRateClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new ExchangeRateClient(properties(APP_ID), builder);
    }

    private static ExchangeRateProperties properties(String appId) {
        return new ExchangeRateProperties(appId, Duration.ofHours(3));
    }

    private void answer(String json) {
        server.expect(request -> { }).andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    @Test
    void fetchLatest_readsEveryCurrency_andSendsTheAppIdOnlyInTheHeader() {
        server.expect(queryParam("symbols", "TRY%2CUSD%2CEUR"))
                .andExpect(header("Authorization", "Token " + APP_ID))
                .andExpect(request -> assertThat(request.getURI().toString())
                        .startsWith("https://openexchangerates.org/api/latest.json?").doesNotContain(APP_ID))
                .andRespond(withSuccess("""
                        {"disclaimer":"x","license":"x","timestamp":1794301200,"base":"USD",
                         "rates":{"EUR":0.812345,"TRY":40.123456,"USD":1}}""", MediaType.APPLICATION_JSON));

        ExchangeRateClient.PublishedRates published = client.fetchLatest();

        assertThat(published.publishedAt()).isEqualTo(Instant.ofEpochSecond(1794301200));
        assertThat(published.perUsd()).containsOnlyKeys(Currency.values());
        assertThat(published.perUsd().get(Currency.TRY)).isEqualTo(new BigDecimal("40.123456"));
        assertThat(published.perUsd().get(Currency.EUR)).isEqualTo(new BigDecimal("0.812345"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"timestamp\":1794301200,\"base\":\"USD\",\"rates\":{\"EUR\":0.8,\"USD\":1}}",           // TRY missing
            "{\"timestamp\":1794301200,\"base\":\"USD\",\"rates\":{\"EUR\":0.8,\"TRY\":0,\"USD\":1}}", // zero rate
            "{\"timestamp\":1794301200,\"base\":\"EUR\",\"rates\":{\"EUR\":1,\"TRY\":50,\"USD\":1.2}}", // not against USD
            "{\"base\":\"USD\",\"rates\":{\"EUR\":0.8,\"TRY\":40,\"USD\":1}}",                          // no time
            "{}"
    })
    void fetchLatest_refusesAnUnusableAnswer(String json) {
        answer(json);

        assertThatThrownBy(() -> client.fetchLatest()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void fetchLatest_failsOnAnErrorStatus_withoutLeakingTheAppId() {
        server.expect(requestTo(org.hamcrest.Matchers.any(String.class)))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON).body("{\"error\":true}"));

        assertThatThrownBy(() -> client.fetchLatest()).isInstanceOf(RuntimeException.class)
                .satisfies(e -> assertThat(e.toString()).doesNotContain(APP_ID));
    }

    // A pasted invisible character: Java's HTTP client refuses the header with an error that repeats its value
    @ParameterizedTest
    @ValueSource(strings = {"made-up\u200B", "made\nup"})
    void fetchLatest_refusesAMalformedAppId_withoutLeakingIt(String appId) {
        ExchangeRateClient malformed = new ExchangeRateClient(properties(appId));

        assertThatThrownBy(malformed::fetchLatest).isInstanceOf(IllegalStateException.class)
                .satisfies(e -> assertThat(e.toString()).contains("OPEN_EXCHANGE_RATES_APP_ID").doesNotContain("made"));
    }

    @Test
    void isConfigured_needsAnAppId_andPropertiesNeverPrintIt() {
        assertThat(client.isConfigured()).isTrue();
        assertThat(new ExchangeRateClient(properties(" ")).isConfigured()).isFalse();
        assertThat(properties(APP_ID).toString()).doesNotContain(APP_ID);
    }
}
