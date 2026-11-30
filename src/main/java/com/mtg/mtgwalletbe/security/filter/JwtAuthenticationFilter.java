package com.mtg.mtgwalletbe.security.filter;

import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.enums.TokenType;
import com.mtg.mtgwalletbe.repository.UserTokenRepository;
import com.mtg.mtgwalletbe.security.service.JwtService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

import static com.mtg.mtgwalletbe.security.SecurityParams.AUTH_WHITELIST;
import static com.mtg.mtgwalletbe.security.SecurityParams.bearerToken;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;

@Profile("!disabled-security")
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    // Same pattern semantics as Spring Security's matchers, so entries like /auth/totp/* match here too
    private static final PathPatterns WHITELIST_PATTERNS = PathPatterns.of(AUTH_WHITELIST);

    private final JwtService jwtService;
    private final UserDetailsService userDetailsService;
    private final UserTokenRepository userTokenRepository;

    static boolean isWhitelisted(String servletPath) {
        return WHITELIST_PATTERNS.matches(servletPath);
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response, @NonNull FilterChain filterChain) throws ServletException, IOException {
        if (isWhitelisted(request.getServletPath())) {
            filterChain.doFilter(request, response);
            return;
        }
        final String jwt = bearerToken(request.getHeader(AUTHORIZATION));
        if (jwt == null) {
            filterChain.doFilter(request, response);
            return;
        }
        final Claims claims;
        try {
            claims = jwtService.parseClaims(jwt); // parsed once, reused below
        } catch (JwtException | IllegalArgumentException e) {
            // Expired or malformed: stay anonymous and let authorization answer 401 (the frontend refreshes on it).
            // Throwing here would escape the filter chain into the servlet error dispatch.
            filterChain.doFilter(request, response);
            return;
        }
        final String username = claims.getSubject();
        if (username != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            final UserDetails userDetails;
            try {
                userDetails = this.userDetailsService.loadUserByUsername(username);
            } catch (UsernameNotFoundException e) {
                // The user is gone (e.g. the account was deleted on another device): anonymous, so 401 as above
                filterChain.doFilter(request, response);
                return;
            }
            var isTokenValid = userTokenRepository.findByToken(jwt)
                    .map(t -> t.isActiveAs(TokenType.BEARER)) // refresh tokens are stored too, but aren't access tokens
                    .orElse(false);
            // Unverified users have no session
            boolean isVerified = userDetails instanceof WalletUser user && user.hasVerifiedEmail();
            if (jwtService.isTokenValid(claims, userDetails) && isTokenValid && isVerified) {
                UsernamePasswordAuthenticationToken authToken = new UsernamePasswordAuthenticationToken(
                        userDetails,
                        null,
                        userDetails.getAuthorities()
                );
                authToken.setDetails(
                        new WebAuthenticationDetailsSource().buildDetails(request)
                );
                SecurityContextHolder.getContext().setAuthentication(authToken);
            }
        }
        filterChain.doFilter(request, response);
    }
}
