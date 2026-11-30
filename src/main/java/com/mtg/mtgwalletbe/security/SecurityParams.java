package com.mtg.mtgwalletbe.security;


import java.util.List;

public class SecurityParams {
    public static final String BEARER_PREFIX = "Bearer ";
    public static final String REGISTER_PATH = "/auth/register";
    public static final String LOGIN_PATH = "/auth/authenticate";
    public static final String VERIFY_EMAIL_PATH = "/email-verification/verify/*";
    public static final String RESEND_VERIFY_EMAIL_PATH = "/email-verification/resend/*";
    public static final String CANCEL_EMAIL_CHANGE_PATH = "/email-verification/cancel-change/*";
    public static final String TOTP_PATH = "/auth/totp/*";
    public static final String REFRESH_TOKEN_PATH = "/auth/refresh-token";
    public static final String LOGOUT_PATH = "/auth/logout";
    public static final String PASSWORD_RESET_REQUEST_PATH = "/auth/password-reset/request";
    public static final String PASSWORD_RESET_PATH = "/auth/password-reset/reset/*";
    public static final String ACCOUNT_RECOVERY_REQUEST_PATH = "/auth/account-recovery/request";
    public static final String ACCOUNT_RECOVERY_PATH = "/auth/account-recovery/recover/*";
    public static final String ACCOUNT_RECOVERY_CANCEL_PATH = "/auth/account-recovery/cancel/*";
    public static final String HEALTH_ACTUATOR_PATH = "/actuator/health";
    public static final String DATABASE_HEALTH_ACTUATOR_PATH = "/actuator/database-health";
    public static final String[] AUTH_WHITELIST = {
            LOGIN_PATH,
            REFRESH_TOKEN_PATH,
            REGISTER_PATH,
            HEALTH_ACTUATOR_PATH,
            DATABASE_HEALTH_ACTUATOR_PATH,
            VERIFY_EMAIL_PATH,
            RESEND_VERIFY_EMAIL_PATH,
            PASSWORD_RESET_REQUEST_PATH,
            PASSWORD_RESET_PATH,
            ACCOUNT_RECOVERY_REQUEST_PATH,
            ACCOUNT_RECOVERY_PATH,
            CANCEL_EMAIL_CHANGE_PATH,
            ACCOUNT_RECOVERY_CANCEL_PATH,
            TOTP_PATH
    };
    /** Requests that send an email: the strictest per-IP limit (RateLimitingFilter). */
    public static final String[] MAIL_SENDING_PATHS = {
            REGISTER_PATH,
            RESEND_VERIFY_EMAIL_PATH,
            PASSWORD_RESET_REQUEST_PATH,
            ACCOUNT_RECOVERY_REQUEST_PATH
    };
    public static final List<String> CORS_ALLOWED_ORIGINS = List.of(
            "http://localhost:3000",
            "https://test-mtgwallet.onrender.com",
            "https://mtgwallet.onrender.com"
    );

    /**
     * Carries the GenericExceptionMessages constant name on expected (4xx) errors, so the frontend can react to a
     * specific error (e.g. NOT_VERIFIED_EMAIL) without matching message text. Set by MtgWalletExceptionHandler.
     */
    public static final String ERROR_CODE_HEADER = "X-Error-Code";
    /** Response headers cross-origin JS may read (CorsConfig). */
    public static final List<String> CORS_EXPOSED_HEADERS = List.of(ERROR_CODE_HEADER);

    /** The token of an Authorization header, or null when the header is missing or isn't a bearer one. */
    public static String bearerToken(String authorizationHeader) {
        return authorizationHeader != null && authorizationHeader.startsWith(BEARER_PREFIX)
                ? authorizationHeader.substring(BEARER_PREFIX.length()) : null;
    }

    private SecurityParams() {
        throw new IllegalStateException("SecurityParams class");
    }
}
