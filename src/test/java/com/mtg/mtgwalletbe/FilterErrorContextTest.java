package com.mtg.mtgwalletbe;

import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

// SEC-11: errors thrown in the filter chain answer through /error, which must not include the exception message. A real
// server, because MockMvc has no error dispatch, and no security, because it answers 401 for an anonymous /error.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"disabled-security", "unittest"})
@Import(FilterErrorContextTest.FailingFilter.class)
class FilterErrorContextTest {
    @LocalServerPort private int port;

    @TestConfiguration
    static class FailingFilter {
        @Bean
        FilterRegistrationBean<Filter> failingFilter() {
            FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>((request, response, chain) -> {
                throw new IllegalStateException("Connection to db-host:5432 refused");
            });
            registration.addUrlPatterns("/settings");
            return registration;
        }
    }

    @Test
    void exceptionInAFilter_doesNotExposeItsMessage() throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/settings")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).contains("\"status\":500").doesNotContain("db-host");
    }
}
