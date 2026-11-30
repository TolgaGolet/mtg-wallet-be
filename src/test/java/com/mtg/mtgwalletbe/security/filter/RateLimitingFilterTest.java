package com.mtg.mtgwalletbe.security.filter;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitingFilterTest {

    private static final int MAX = 3;
    private final RateLimitingFilter filter = new RateLimitingFilter(MAX, 60, 10, 5);

    private int call(String remoteAddr, String forwardedFor) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/test");
        request.setRemoteAddr(remoteAddr);
        if (forwardedFor != null) {
            request.addHeader("X-Forwarded-For", forwardedFor);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }

    @Test
    void blocksAfterMaxRequestsPerIp() throws Exception {
        for (int i = 0; i < MAX; i++) {
            assertThat(call("1.1.1.1", null)).isEqualTo(200);
        }
        assertThat(call("1.1.1.1", null)).isEqualTo(429);
        assertThat(call("2.2.2.2", null)).isEqualTo(200);
    }

    // Regression for CQ-13: a client-supplied X-Forwarded-For must not create a fresh bucket
    @Test
    void spoofedForwardedForDoesNotBypassLimit() throws Exception {
        for (int i = 0; i < MAX; i++) {
            call("1.1.1.1", "10.0.0." + i);
        }
        assertThat(call("1.1.1.1", "9.9.9.9")).isEqualTo(429);
    }

    // Regression for CQ-13: counting is atomic, so parallel requests can't exceed the limit
    @Test
    void parallelRequestsAreCountedAtomically() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                calls.add(() -> call("3.3.3.3", null));
            }
            long passed = 0;
            for (Future<Integer> f : pool.invokeAll(calls)) {
                if (f.get() == 200) {
                    passed++;
                }
            }
            assertThat(passed).isEqualTo(MAX);
        } finally {
            pool.shutdownNow();
        }
    }

    private static int allowed(RateLimitingFilter filter, String path) throws Exception {
        for (int i = 0; i < 30; i++) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
            request.setServletPath(path);
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request, response, new MockFilterChain());
            if (response.getStatus() == 429) {
                return i;
            }
        }
        return 30;
    }

    // SEC-03 / SEC-06: stricter per-IP limits for guessable secrets and email-sending requests
    @Test
    void credentialAndMailPathsHaveTheirOwnLimits() throws Exception {
        for (String[] expected : new String[][]{
                {"/auth/authenticate", "10"}, {"/auth/totp/verify", "10"}, {"/auth/register", "5"},
                {"/auth/password-reset/request", "5"}, {"/email-verification/resend/alice", "5"},
                {"/auth/refresh-token", "30"}, {"/auth/logout", "30"}, {"/transaction/create", "30"}}) {
            assertThat(allowed(new RateLimitingFilter(1000, 60, 10, 5), expected[0])).as(expected[0]).isEqualTo(Integer.parseInt(expected[1]));
        }
    }
}
