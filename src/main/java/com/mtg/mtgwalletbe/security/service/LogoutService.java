package com.mtg.mtgwalletbe.security.service;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import org.springframework.stereotype.Service;

import static com.mtg.mtgwalletbe.security.SecurityParams.bearerToken;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;

@Service
@RequiredArgsConstructor
public class LogoutService implements LogoutHandler {
    private final TrustedDeviceService trustedDeviceService;

    @Override
    public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        final String jwt = bearerToken(request.getHeader(AUTHORIZATION));
        if (jwt == null) {
            return;
        }
        // Ends this session only (access and refresh token); the user's other devices stay logged in
        trustedDeviceService.logout(jwt);
        SecurityContextHolder.clearContext();
    }
}
