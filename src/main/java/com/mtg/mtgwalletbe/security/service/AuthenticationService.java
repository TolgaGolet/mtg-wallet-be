package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.entity.TrustedDevice;
import com.mtg.mtgwalletbe.security.audit.SecurityEventType;
import com.mtg.mtgwalletbe.security.audit.SecurityAuditService;
import com.mtg.mtgwalletbe.security.api.response.BackupCodesResponse;
import com.mtg.mtgwalletbe.security.api.request.TotpSetupRequest;
import com.mtg.mtgwalletbe.exception.CredentialsRejectedException;
import com.mtg.mtgwalletbe.entity.UserToken;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.enums.TokenType;
import com.mtg.mtgwalletbe.exception.MtgWalletGenericException;
import com.mtg.mtgwalletbe.exception.enums.GenericExceptionMessages;
import com.mtg.mtgwalletbe.repository.UserTokenRepository;
import com.mtg.mtgwalletbe.repository.WalletUserRepository;
import com.mtg.mtgwalletbe.security.api.request.AuthenticationRequest;
import com.mtg.mtgwalletbe.security.api.request.RegisterRequest;
import com.mtg.mtgwalletbe.security.api.request.TotpReauthenticationRequest;
import com.mtg.mtgwalletbe.security.api.request.TotpVerificationRequest;
import com.mtg.mtgwalletbe.security.api.response.AuthenticationResponse;
import com.mtg.mtgwalletbe.security.api.response.TotpSetupResponse;
import com.mtg.mtgwalletbe.service.UserService;
import dev.samstevens.totp.exceptions.QrGenerationException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import com.mtg.mtgwalletbe.service.DefaultDataService;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

import static com.mtg.mtgwalletbe.entity.auditing.AuditAwareImpl.SYSTEM_USER;
import static com.mtg.mtgwalletbe.security.SecurityParams.bearerToken;

@Profile("!disabled-security")
@Service
@RequiredArgsConstructor
@Transactional(noRollbackFor = CredentialsRejectedException.class)
public class AuthenticationService {
    private final CredentialGuard credentialGuard;
    private final WalletUserRepository walletUserRepository;
    private final UserTokenRepository userTokenRepository;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final EmailVerificationService emailVerificationService;
    private final EmailChangeService emailChangeService;
    private final EmailAvailability emailAvailability;
    private final TotpService totpService;
    private final TwoFactorService twoFactorService;
    private final BackupCodeService backupCodeService;
    private final TrustedDeviceService trustedDeviceService;
    private final UserService userService;
    private final DefaultDataService defaultDataService;
    private final SecurityAuditService audit;

    /**
     * Issues no token: the user logs in after verifying the email. A taken email answers exactly like a free one (its
     * owner gets a notice instead), so sign-up doesn't reveal which addresses have an account.
     */
    public AuthenticationResponse register(RegisterRequest request) throws MtgWalletGenericException {
        if (walletUserRepository.findByUsername(request.getUsername()).isPresent()) {
            throw new MtgWalletGenericException(GenericExceptionMessages.USERNAME_ALREADY_EXISTS);
        }
        if (request.getUsername().equalsIgnoreCase(SYSTEM_USER)) {
            throw new MtgWalletGenericException(GenericExceptionMessages.SYSTEM_USERNAME_NOT_ALLOWED);
        }
        String passwordHash = passwordEncoder.encode(request.getPassword()); // in both cases, for similar timing
        if (emailAvailability.isTaken(request.getEmail())) {
            emailChangeService.notifyOwnerOfTakenAddress(request.getEmail());
            audit.failure(SecurityEventType.REGISTER, null);
        } else {
            WalletUser savedUser = walletUserRepository.save(WalletUser.builder()
                    .username(request.getUsername())
                    .email(request.getEmail())
                    .name(request.getName())
                    .surname(request.getSurname())
                    .password(passwordHash)
                    .isDefaultsCreated(Boolean.FALSE)
                    .isEmailVerified(Boolean.FALSE)
                    .totpEnabled(Boolean.FALSE)
                    .build());
            emailVerificationService.createVerificationToken(savedUser);
            audit.success(SecurityEventType.REGISTER, savedUser.getId());
        }
        return AuthenticationResponse.builder()
                .emailVerificationRequired(true)
                .build();
    }

    public WalletUser authenticateUser(String username, String password, String deviceToken) throws MtgWalletGenericException {
        WalletUser user = credentialGuard.login(username, password, deviceToken);
        if (!user.hasVerifiedEmail()) {
            throw new MtgWalletGenericException(GenericExceptionMessages.NOT_VERIFIED_EMAIL);
        }
        // Verification creates them; this covers accounts verified before it did (a no-op once created)
        defaultDataService.createDefaultsFor(user);
        return user;
    }

    public AuthenticationResponse authenticate(AuthenticationRequest request) throws MtgWalletGenericException {
        WalletUser user = authenticateUser(request.getUsername(), request.getPassword(), request.getDeviceToken());
        if (twoFactorService.isRequired(user)) {
            return AuthenticationResponse.builder()
                    .totpRequired(true)
                    .build();
        }
        return loggedIn(user, request.getDeviceToken());
    }

    /** The end of a complete login (password, and second factor when on): only here a device becomes trusted. */
    private AuthenticationResponse loggedIn(WalletUser user, String deviceToken) {
        audit.success(SecurityEventType.LOGIN, user.getId());
        TrustedDeviceService.Trusted trusted = trustedDeviceService.trust(user, deviceToken);
        AuthenticationResponse response = issueSession(user, trusted.device());
        response.setDeviceToken(trusted.newToken());
        return response;
    }

    /**
     * Starts or rotates the session of one device. Only that device's earlier tokens are ended: the user stays logged
     * in everywhere else.
     */
    private AuthenticationResponse issueSession(WalletUser user, TrustedDevice device) {
        var jwtToken = jwtService.generateToken(user);
        var refreshToken = jwtService.generateRefreshToken(user);
        trustedDeviceService.endSession(user.getId(), device);
        userTokenRepository.deleteInactive(user.getId()); // revoked ones are of no use any more
        saveUserToken(user, device, jwtToken, TokenType.BEARER);
        saveUserToken(user, device, refreshToken, TokenType.REFRESH);

        return AuthenticationResponse.builder()
                .accessToken(jwtToken)
                .refreshToken(refreshToken)
                .build();
    }

    private void saveUserToken(WalletUser user, TrustedDevice device, String jwtToken, TokenType tokenType) {
        var token = UserToken.builder()
                .user(user)
                .device(device)
                .token(jwtToken)
                .tokenType(tokenType)
                .expired(false)
                .revoked(false)
                .build();
        userTokenRepository.save(token);
    }

    public TotpSetupResponse setupTotp(HttpServletRequest request) throws QrGenerationException, MtgWalletGenericException {
        var user = resolveSessionFromBearer(request, TokenKind.ACCESS).getUser();
        requireTotpOff(user);

        String secret = totpService.generateSecret();
        String qrCodeImage = totpService.getQrCodeImageUri(secret, user.getUsername());

        user.setPendingTotpSecret(secret);
        walletUserRepository.save(user);

        return TotpSetupResponse.builder()
                .qrCodeImage(qrCodeImage)
                .secret(secret)
                .build();
    }

    /** A session alone must not change 2FA: a stolen one could lock the owner out. */
    public AuthenticationResponse verifyAndEnableTotp(HttpServletRequest request, TotpSetupRequest totpRequest) throws MtgWalletGenericException {
        UserToken session = resolveSessionFromBearer(request, TokenKind.ACCESS);
        WalletUser user = session.getUser();
        requireTotpOff(user);
        credentialGuard.requirePassword(user, totpRequest.getPassword());
        credentialGuard.requirePendingTotp(user, totpRequest.getCode());
        // The user is locked now: a session that was ended meanwhile (logout, device removed) must not get new tokens
        consume(session);

        List<String> backupCodes = twoFactorService.enable(user);
        userService.revokeAllSessions(user.getId()); // sessions from before 2FA never proved the second factor
        AuthenticationResponse response = issueSession(user, session.getDevice());
        response.setBackupCodes(backupCodes);
        return response;
    }

    private static void requireTotpOff(WalletUser user) throws MtgWalletGenericException {
        if (Boolean.TRUE.equals(user.getTotpEnabled())) {
            throw new MtgWalletGenericException(GenericExceptionMessages.TOTP_ALREADY_ENABLED);
        }
    }

    /** The session's user, once password and second factor are proven again. */
    private WalletUser reauthenticateWithTotp(HttpServletRequest request, String password, String code) throws MtgWalletGenericException {
        WalletUser user = resolveSessionFromBearer(request, TokenKind.ACCESS).getUser();
        if (!Boolean.TRUE.equals(user.getTotpEnabled())) {
            throw new MtgWalletGenericException(GenericExceptionMessages.TOTP_NOT_ENABLED);
        }
        credentialGuard.requirePassword(user, password);
        credentialGuard.requireSecondFactor(user, code);
        return user;
    }

    public AuthenticationResponse verifyTotp(TotpVerificationRequest request) throws MtgWalletGenericException {
        WalletUser user = authenticateUser(request.getUsername(), request.getPassword(), request.getDeviceToken());
        if (twoFactorService.isRequired(user)) { // false: turned off since the password step
            credentialGuard.requireSecondFactorForLogin(user, request.getVerificationCode(), request.getDeviceToken());
        }
        return loggedIn(user, request.getDeviceToken());
    }

    public void disableTotp(HttpServletRequest request, TotpReauthenticationRequest totpRequest) throws MtgWalletGenericException {
        WalletUser user = reauthenticateWithTotp(request, totpRequest.getPassword(), totpRequest.getCode());
        twoFactorService.disable(user);
    }

    /** Replaces the backup codes; users who turned 2FA on before they existed get their first ones here. */
    public BackupCodesResponse regenerateBackupCodes(HttpServletRequest request, TotpReauthenticationRequest totpRequest) throws MtgWalletGenericException {
        WalletUser user = reauthenticateWithTotp(request, totpRequest.getPassword(), totpRequest.getCode());
        audit.success(SecurityEventType.BACKUP_CODES_REGENERATED, user.getId());
        return new BackupCodesResponse(backupCodeService.regenerate(user));
    }

    public AuthenticationResponse refreshToken(HttpServletRequest request) throws MtgWalletGenericException {
        UserToken session = resolveSessionFromBearer(request, TokenKind.REFRESH);
        WalletUser user = session.getUser();
        // Locked, then used up in one statement: of two parallel uses one succeeds, and a session that is being
        // ended at the same time (device removed, password changed) can't be brought back
        walletUserRepository.findByIdForUpdate(user.getId());
        consume(session);
        TrustedDevice device = session.getDevice();
        if (device != null) {
            trustedDeviceService.markUsed(device);
        }
        return issueSession(user, device);
    }

    /** Uses the token up; call with the user row locked. Fails when the session was ended since it was resolved. */
    private void consume(UserToken session) throws MtgWalletGenericException {
        if (userTokenRepository.consume(session.getId()) == 0) {
            throw new MtgWalletGenericException(GenericExceptionMessages.JWT_NOT_VALID);
        }
    }

    private enum TokenKind {ACCESS, REFRESH}

    /**
     * Single place for bearer-token handling on endpoints the JWT filter doesn't authenticate (whitelisted paths).
     * Both kinds must match an active UserToken row of their own type (BEARER for access, the same rule as
     * JwtAuthenticationFilter; REFRESH for refresh), so whatever deletes or revokes the row ends the session.
     * The user is the row's owner, not a lookup by the token's username, which may since belong to another account.
     */
    private UserToken resolveSessionFromBearer(HttpServletRequest request, TokenKind expected) throws MtgWalletGenericException {
        final String token = bearerToken(request.getHeader(HttpHeaders.AUTHORIZATION));
        if (token == null) {
            throw new MtgWalletGenericException(GenericExceptionMessages.AUTHORIZATION_HEADER_MISSING);
        }
        final Claims claims;
        try {
            claims = jwtService.parseClaims(token); // parsed once for subject, type and expiry
        } catch (ExpiredJwtException e) {
            throw new MtgWalletGenericException(GenericExceptionMessages.JWT_EXPIRED);
        } catch (JwtException | IllegalArgumentException e) {
            throw new MtgWalletGenericException(GenericExceptionMessages.JWT_NOT_VALID);
        }
        final String username = claims.getSubject();
        final String tokenType = JwtService.tokenTypeOf(claims);
        if (username == null) {
            throw new MtgWalletGenericException(GenericExceptionMessages.JWT_SUBJECT_MISSING);
        }
        final TokenType expectedRowType = expected == TokenKind.ACCESS ? TokenType.BEARER : TokenType.REFRESH;
        final String wrongClaimType = expected == TokenKind.ACCESS ? JwtService.REFRESH_TOKEN_TYPE : JwtService.ACCESS_TOKEN_TYPE;
        Optional<UserToken> stored = userTokenRepository.findByToken(token).filter(t -> t.isActiveAs(expectedRowType));
        if (wrongClaimType.equals(tokenType) || stored.isEmpty()) {
            throw new MtgWalletGenericException(GenericExceptionMessages.JWT_NOT_VALID);
        }
        WalletUser user = stored.get().getUser();
        // Unverified users have no session: tokens from before registration stopped issuing them don't count
        if (!jwtService.isTokenValid(claims, user) || !user.hasVerifiedEmail()) {
            throw new MtgWalletGenericException(GenericExceptionMessages.JWT_NOT_VALID);
        }
        return stored.get();
    }
}
