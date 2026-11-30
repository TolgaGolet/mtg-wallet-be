package com.mtg.mtgwalletbe.util;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.function.Function;

import static com.mtg.mtgwalletbe.entity.SecurityEvent.IP_MAX_LENGTH;
import static com.mtg.mtgwalletbe.entity.SecurityEvent.USER_AGENT_MAX_LENGTH;

/** Facts about the HTTP request being handled on this thread, cut to their column's length; null outside a request. */
public final class ClientRequest {
    private ClientRequest() {
    }

    public static String ip() {
        return read(HttpServletRequest::getRemoteAddr, IP_MAX_LENGTH);
    }

    /** Clients can send any length. */
    public static String userAgent() {
        return read(request -> request.getHeader(HttpHeaders.USER_AGENT), USER_AGENT_MAX_LENGTH);
    }

    private static String read(Function<HttpServletRequest, String> fact, int maxLength) {
        String value = RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                ? fact.apply(attributes.getRequest()) : null;
        return value == null || value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
