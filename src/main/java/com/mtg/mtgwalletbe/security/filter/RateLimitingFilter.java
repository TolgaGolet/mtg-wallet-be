package com.mtg.mtgwalletbe.security.filter;

import static com.mtg.mtgwalletbe.security.SecurityParams.LOGOUT_PATH;
import static com.mtg.mtgwalletbe.security.SecurityParams.REFRESH_TOKEN_PATH;
import static com.mtg.mtgwalletbe.security.SecurityParams.MAIL_SENDING_PATHS;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fixed-window rate limiting per client IP (in-memory, per instance), with stricter limits for /auth/** and for
 * requests that send an email. Per-account limits are in CredentialGuard and MailThrottleService.
 * <p>
 * The client IP is {@code request.getRemoteAddr()}. With {@code server.forward-headers-strategy=native},
 * Tomcat sets it from X-Forwarded-For only when the request comes from a trusted (private-range) proxy,
 * so clients can't pick their own key by spoofing the header.
 */
@Profile("!disabled-security")
@Component
public class RateLimitingFilter extends OncePerRequestFilter {

    static final long MAX_TRACKED_CLIENTS = 100_000;

    private static final PathPatterns MAIL_PATTERNS = PathPatterns.of(MAIL_SENDING_PATHS);

    private final Cache<String, AtomicInteger> requestCountsPerIpAddress;
    private final Cache<String, AtomicInteger> authRequestCounts;
    private final Cache<String, AtomicInteger> mailRequestCounts;
    private final int rateLimitingMaxRequestsPerDuration;
    private final int authRateLimitPerMinute;
    private final int mailRateLimitPerMinute;

    public RateLimitingFilter(@Value("${mtgWallet.security.rateLimitingMaxRequestsPerDuration}") int rateLimitingMaxRequestsPerDuration,
                              @Value("${mtgWallet.security.rateLimitingDurationInSeconds}") long rateLimitingDurationInSeconds,
                              @Value("${mtgWallet.security.authRateLimitPerMinute:10}") int authRateLimitPerMinute,
                              @Value("${mtgWallet.security.mailRateLimitPerMinute:5}") int mailRateLimitPerMinute) {
        super();
        this.rateLimitingMaxRequestsPerDuration = rateLimitingMaxRequestsPerDuration;
        this.authRateLimitPerMinute = authRateLimitPerMinute;
        this.mailRateLimitPerMinute = mailRateLimitPerMinute;
        this.requestCountsPerIpAddress = counters(rateLimitingDurationInSeconds);
        this.authRequestCounts = counters(60);
        this.mailRequestCounts = counters(60);
    }

    private static Cache<String, AtomicInteger> counters(long seconds) {
        // expireAfterWrite: the window starts at the client's first request; counter updates don't re-write the entry
        return Caffeine.newBuilder()
                .maximumSize(MAX_TRACKED_CLIENTS)
                .expireAfterWrite(seconds, TimeUnit.SECONDS)
                .build();
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response, @NonNull FilterChain filterChain)
            throws IOException, ServletException {
        if (isRateLimitExceeded(request)) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.getWriter().write("Too many requests");
            return;
        }
        filterChain.doFilter(request, response);
    }

    private boolean isRateLimitExceeded(HttpServletRequest request) {
        String clientIpAddress = request.getRemoteAddr();
        if (exceeds(requestCountsPerIpAddress, clientIpAddress, rateLimitingMaxRequestsPerDuration)) {
            return true;
        }
        String path = request.getServletPath() + (request.getPathInfo() == null ? "" : request.getPathInfo());
        if (MAIL_PATTERNS.matches(path) && exceeds(mailRequestCounts, clientIpAddress, mailRateLimitPerMinute)) {
            return true;
        }
        return isCredentialPath(path) && exceeds(authRequestCounts, clientIpAddress, authRateLimitPerMinute);
    }

    /** Refresh and logout are routine, several tabs or people share an IP, and neither takes a guessable secret. */
    private static boolean isCredentialPath(String path) {
        return path.startsWith("/auth/") && !path.equals(REFRESH_TOKEN_PATH) && !path.equals(LOGOUT_PATH);
    }

    private static boolean exceeds(Cache<String, AtomicInteger> counters, String clientIpAddress, int max) {
        return counters.get(clientIpAddress, key -> new AtomicInteger()).incrementAndGet() > max;
    }
}
