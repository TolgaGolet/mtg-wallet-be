package com.mtg.mtgwalletbe.security.service;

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
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

// Regression for CQ-11: one bearer-token resolver with token-type and revocation checks
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuthenticationServiceTest {

    private static final String TOKEN = "header.payload.signature";

    @Mock private CredentialGuard credentialGuard;
    @Mock private EmailChangeService emailChangeService;
    @Mock private EmailAvailability emailAvailability;
    @Mock private TwoFactorService twoFactorService;
    @Mock private BackupCodeService backupCodeService;
    @Mock private TrustedDeviceService trustedDeviceService;
    @Mock private com.mtg.mtgwalletbe.security.audit.SecurityAuditService audit;
    @Mock private WalletUserRepository walletUserRepository;
    @Mock private UserTokenRepository userTokenRepository;
    @Mock private JwtService jwtService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private EmailVerificationService emailVerificationService;
    @Mock private TotpService totpService;
    @Mock private com.mtg.mtgwalletbe.service.UserService userService;
    @Mock private com.mtg.mtgwalletbe.service.DefaultDataService defaultDataService;
    @InjectMocks private AuthenticationService service;

    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final Claims claims = mock(Claims.class);
    private WalletUser user;
    private final com.mtg.mtgwalletbe.entity.TrustedDevice device = new com.mtg.mtgwalletbe.entity.TrustedDevice();

    @BeforeEach
    void setUp() throws Exception {
        request.addHeader("Authorization", "Bearer " + TOKEN);
        user = WalletUser.builder().id(1L).username("alice").isEmailVerified(true).build();
        when(credentialGuard.login("alice", "secret", null)).thenReturn(user);
        when(credentialGuard.login("alice", "wrong", null)).thenThrow(new CredentialsRejectedException(GenericExceptionMessages.BAD_USERNAME_OR_PASSWORD));
        when(twoFactorService.isRequired(any())).thenAnswer(inv -> Boolean.TRUE.equals(inv.<WalletUser>getArgument(0).getTotpEnabled()));
        when(trustedDeviceService.trust(any(), any())).thenReturn(new TrustedDeviceService.Trusted(device, "device-token"));
        when(userTokenRepository.consume(any())).thenReturn(1);
        when(jwtService.parseClaims(TOKEN)).thenReturn(claims);
        when(claims.getSubject()).thenReturn("alice");
        when(walletUserRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(jwtService.isTokenValid(claims, user)).thenReturn(true);
        when(jwtService.generateToken(any())).thenReturn("new-access");
        when(jwtService.generateRefreshToken(any())).thenReturn("new-refresh");
    }

    private static GenericExceptionMessages errorOf(Throwable e) {
        return ((MtgWalletGenericException) e).getError();
    }

    private UserToken storedToken(TokenType type, boolean revoked) {
        return UserToken.builder().token(TOKEN).tokenType(type).user(user).revoked(revoked).expired(revoked).build();
    }

    @Test
    void refresh_withRefreshToken_issuesNewTokens_andStoresTheNewRefreshToken() throws Exception {
        when(claims.get(JwtService.TOKEN_TYPE_CLAIM, String.class)).thenReturn(JwtService.REFRESH_TOKEN_TYPE);
        when(userTokenRepository.findByToken(TOKEN)).thenReturn(Optional.of(storedToken(TokenType.REFRESH, false)));

        AuthenticationResponse response = service.refreshToken(request);

        assertThat(response.getAccessToken()).isEqualTo("new-access");
        assertThat(response.getRefreshToken()).isEqualTo("new-refresh");
        ArgumentCaptor<UserToken> saved = ArgumentCaptor.forClass(UserToken.class);
        verify(userTokenRepository, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(UserToken::getToken, UserToken::getTokenType)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("new-access", TokenType.BEARER),
                        org.assertj.core.groups.Tuple.tuple("new-refresh", TokenType.REFRESH));
    }

    // Regression: refresh tokens weren't stored, so logout / account deletion couldn't revoke them
    @Test
    void refresh_withoutStoredRow_isRejected() {
        when(claims.get(JwtService.TOKEN_TYPE_CLAIM, String.class)).thenReturn(JwtService.REFRESH_TOKEN_TYPE);
        when(userTokenRepository.findByToken(TOKEN)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.refreshToken(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.JWT_NOT_VALID));
    }

    @Test
    void refresh_withRevokedRefreshToken_isRejected() {
        when(claims.get(JwtService.TOKEN_TYPE_CLAIM, String.class)).thenReturn(JwtService.REFRESH_TOKEN_TYPE);
        when(userTokenRepository.findByToken(TOKEN)).thenReturn(Optional.of(storedToken(TokenType.REFRESH, true)));

        assertThatThrownBy(() -> service.refreshToken(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.JWT_NOT_VALID));
        verify(jwtService, never()).generateToken(any());
    }

    // Regression: the user came from the token's username, which a deleted account frees for someone else
    @Test
    void refresh_issuesTokensForTheTokenOwner_notByUsernameLookup() throws Exception {
        when(claims.get(JwtService.TOKEN_TYPE_CLAIM, String.class)).thenReturn(JwtService.REFRESH_TOKEN_TYPE);
        when(userTokenRepository.findByToken(TOKEN)).thenReturn(Optional.of(storedToken(TokenType.REFRESH, false)));
        when(walletUserRepository.findByUsername("alice")).thenReturn(Optional.of(WalletUser.builder().id(2L).username("alice").build()));

        service.refreshToken(request);

        verify(jwtService).generateToken(user);
        verify(walletUserRepository, never()).findByUsername(any());
    }

    @Test
    void refresh_withAccessTokenByTypeClaim_isRejected() {
        when(claims.get(JwtService.TOKEN_TYPE_CLAIM, String.class)).thenReturn(JwtService.ACCESS_TOKEN_TYPE);

        assertThatThrownBy(() -> service.refreshToken(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.JWT_NOT_VALID));
    }

    // Tokens issued before the "typ" claim existed: access tokens are recognised by their UserToken row
    @Test
    void refresh_withLegacyAccessTokenWithoutTypeClaim_isRejected() {
        when(claims.get(JwtService.TOKEN_TYPE_CLAIM, String.class)).thenReturn(null);
        when(userTokenRepository.findByToken(TOKEN)).thenReturn(Optional.of(storedToken(TokenType.BEARER, false)));

        assertThatThrownBy(() -> service.refreshToken(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.JWT_NOT_VALID));
    }

    @Test
    void totpSetup_withRevokedAccessToken_isRejected() {
        when(claims.get(JwtService.TOKEN_TYPE_CLAIM, String.class)).thenReturn(JwtService.ACCESS_TOKEN_TYPE);
        when(userTokenRepository.findByToken(TOKEN)).thenReturn(Optional.of(storedToken(TokenType.BEARER, true)));

        assertThatThrownBy(() -> service.setupTotp(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.JWT_NOT_VALID));
        verify(totpService, never()).generateSecret();
    }

    @Test
    void totpSetup_withRefreshToken_isRejected() {
        when(claims.get(JwtService.TOKEN_TYPE_CLAIM, String.class)).thenReturn(JwtService.REFRESH_TOKEN_TYPE);

        assertThatThrownBy(() -> service.setupTotp(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.JWT_NOT_VALID));
    }

    // Refresh rows are active UserTokens too; they must not pass as access tokens
    @Test
    void totpSetup_withStoredRefreshTokenWithoutTypeClaim_isRejected() {
        when(claims.get(JwtService.TOKEN_TYPE_CLAIM, String.class)).thenReturn(null);
        when(userTokenRepository.findByToken(TOKEN)).thenReturn(Optional.of(storedToken(TokenType.REFRESH, false)));

        assertThatThrownBy(() -> service.setupTotp(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.JWT_NOT_VALID));
    }

    @Test
    void missingHeader_isRejected() {
        MockHttpServletRequest noHeader = new MockHttpServletRequest();

        assertThatThrownBy(() -> service.refreshToken(noHeader))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.AUTHORIZATION_HEADER_MISSING));
    }

    @Test
    void expiredToken_mapsToJwtExpired() {
        when(jwtService.parseClaims(TOKEN)).thenThrow(mock(ExpiredJwtException.class));

        assertThatThrownBy(() -> service.refreshToken(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.JWT_EXPIRED));
    }

    // Regression: accounts verified before verification created the defaults had no way left to get them
    @Test
    void login_createsMissingDefaults() throws Exception {
        user.setIsEmailVerified(Boolean.TRUE);

        service.authenticateUser("alice", "secret", null);

        verify(defaultDataService).createDefaultsFor(user);
    }

    @Test
    void login_withUnverifiedEmail_createsNoDefaults() {
        user.setIsEmailVerified(Boolean.FALSE);

        assertThatThrownBy(() -> service.authenticateUser("alice", "secret", null)).isInstanceOf(MtgWalletGenericException.class);

        verifyNoInteractions(defaultDataService);
    }

    // --- register ---

    private static RegisterRequest registerRequest(String username) {
        return RegisterRequest.builder().username(username).email(username + "@example.com")
                .name("Name").surname("Surname").password("plain-password").build();
    }

    @Test
    void register_savesUnverifiedUserWithHashedPassword_andSendsVerification() throws Exception {
        when(walletUserRepository.findByUsername("bob")).thenReturn(Optional.empty());
        when(passwordEncoder.encode("plain-password")).thenReturn("hashed");
        when(walletUserRepository.save(any(WalletUser.class))).thenAnswer(inv -> inv.getArgument(0));

        AuthenticationResponse response = service.register(registerRequest("bob"));

        ArgumentCaptor<WalletUser> saved = ArgumentCaptor.forClass(WalletUser.class);
        verify(walletUserRepository).save(saved.capture());
        WalletUser newUser = saved.getValue();
        assertThat(newUser.getPassword()).isEqualTo("hashed");
        assertThat(newUser.getIsEmailVerified()).isFalse();
        assertThat(newUser.getTotpEnabled()).isFalse();
        assertThat(newUser.getIsDefaultsCreated()).isFalse();
        verify(emailVerificationService).createVerificationToken(newUser);
        assertThat(response.isEmailVerificationRequired()).isTrue();
        // Regression for SEC-05: registering answered a working access token for an unverified user
        assertThat(response.getAccessToken()).isNull();
        assertThat(response.getRefreshToken()).isNull();
        verify(userTokenRepository, never()).save(any());
    }

    @Test
    void register_existingUsername_isRejected() {
        assertThatThrownBy(() -> service.register(registerRequest("alice")))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.USERNAME_ALREADY_EXISTS));
        verify(walletUserRepository, never()).save(any());
    }

    // Regression for SEC-08: a taken email answered 409, which told anyone who has an account
    @Test
    void register_takenEmail_answersLikeAFreeOne_andTellsOnlyTheOwner() throws Exception {
        when(walletUserRepository.findByUsername("bob")).thenReturn(Optional.empty());
        when(emailAvailability.isTaken("bob@example.com")).thenReturn(true);

        AuthenticationResponse response = service.register(registerRequest("bob"));

        assertThat(response).isEqualTo(AuthenticationResponse.builder().emailVerificationRequired(true).build());
        verify(passwordEncoder).encode("plain-password"); // the same work either way
        verify(emailChangeService).notifyOwnerOfTakenAddress("bob@example.com");
        verify(walletUserRepository, never()).save(any());
    }

    // Regression for SEC-05: tokens of unverified users kept working
    @Test
    void refresh_ofAnUnverifiedUser_isRejected() {
        when(claims.get(JwtService.TOKEN_TYPE_CLAIM, String.class)).thenReturn(JwtService.REFRESH_TOKEN_TYPE);
        when(userTokenRepository.findByToken(TOKEN)).thenReturn(Optional.of(storedToken(TokenType.REFRESH, false)));
        user.setIsEmailVerified(false);

        assertThatThrownBy(() -> service.refreshToken(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.JWT_NOT_VALID));
    }

    // The auditing user name must never belong to a real account, in any letter case
    @ParameterizedTest
    @ValueSource(strings = {"system", "SYSTEM", "System", "sYsTeM"})
    void register_systemUsernameInAnyCase_isRejected(String username) {
        when(walletUserRepository.findByUsername(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.register(registerRequest(username)))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.SYSTEM_USERNAME_NOT_ALLOWED));
        verify(walletUserRepository, never()).save(any());
    }

    // --- login ---

    @Test
    void login_badCredentials_mapsToBadUsernameOrPassword() {

        assertThatThrownBy(() -> service.authenticate(AuthenticationRequest.builder().username("alice").password("wrong").build()))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.BAD_USERNAME_OR_PASSWORD));
        verify(jwtService, never()).generateToken(any());
    }

    @Test
    void login_withoutTotp_endsOnlyThisDevicesSession_andIssuesBothTokens() throws Exception {
        user.setIsEmailVerified(Boolean.TRUE);
        user.setTotpEnabled(Boolean.FALSE);

        AuthenticationResponse response = service.authenticate(AuthenticationRequest.builder().username("alice").password("secret").build());

        assertThat(response.getAccessToken()).isEqualTo("new-access");
        assertThat(response.getRefreshToken()).isEqualTo("new-refresh");
        assertThat(response.isTotpRequired()).isFalse();
        var order = inOrder(trustedDeviceService, userTokenRepository);
        order.verify(trustedDeviceService).endSession(1L, device);
        order.verify(userTokenRepository, times(2)).save(any(UserToken.class));
        verifyNoInteractions(userService); // other devices stay logged in
    }

    @Test
    void login_withTotpEnabled_asksForTheCode_withoutIssuingTokens() throws Exception {
        user.setIsEmailVerified(Boolean.TRUE);
        user.setTotpEnabled(Boolean.TRUE);

        AuthenticationResponse response = service.authenticate(AuthenticationRequest.builder().username("alice").password("secret").build());

        assertThat(response.isTotpRequired()).isTrue();
        assertThat(response.getAccessToken()).isNull();
        assertThat(response.getRefreshToken()).isNull();
        verify(jwtService, never()).generateToken(any());
        verify(userTokenRepository, never()).save(any());
    }

    // --- TOTP ---

    private void activeAccessToken() {
        when(claims.get(JwtService.TOKEN_TYPE_CLAIM, String.class)).thenReturn(JwtService.ACCESS_TOKEN_TYPE);
        when(userTokenRepository.findByToken(TOKEN)).thenReturn(Optional.of(storedToken(TokenType.BEARER, false)));
    }

    private static TotpSetupRequest setupRequest() {
        return TotpSetupRequest.builder().code("123456").password("secret").build();
    }

    private static TotpReauthenticationRequest reauthenticationRequest() {
        return TotpReauthenticationRequest.builder().code("123456").password("secret").build();
    }

    @Test
    void totpSetup_storesThePendingSecretOnTheTokenOwner_andReturnsQrCode() throws Exception {
        activeAccessToken();
        when(totpService.generateSecret()).thenReturn("SECRET");
        when(totpService.getQrCodeImageUri("SECRET", "alice")).thenReturn("qr-base64");

        var response = service.setupTotp(request);

        assertThat(response.getSecret()).isEqualTo("SECRET");
        assertThat(response.getQrCodeImage()).isEqualTo("qr-base64");
        assertThat(user.getPendingTotpSecret()).isEqualTo("SECRET");
        assertThat(user.getTotpSecret()).isNull();
    }

    // Regression for SEC-04: a session alone replaced the secret of enabled 2FA and locked the owner out
    @Test
    void totpSetup_whileEnabled_isRefused_andKeepsTheSecret() {
        activeAccessToken();
        user.setTotpEnabled(true);
        user.setTotpSecret("OLD");

        assertThatThrownBy(() -> service.setupTotp(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.TOTP_ALREADY_ENABLED));
        assertThat(user.getTotpSecret()).isEqualTo("OLD");
        verify(totpService, never()).generateSecret();
    }

    @Test
    void totpEnable_checksPasswordAndCode_thenIssuesFreshTokensAndBackupCodes() throws Exception {
        activeAccessToken();
        when(twoFactorService.enable(user)).thenReturn(List.of("AAAA-BBBB-CCCC"));

        AuthenticationResponse response = service.verifyAndEnableTotp(request, setupRequest());

        var order = inOrder(credentialGuard, twoFactorService);
        order.verify(credentialGuard).requirePassword(user, "secret");
        order.verify(credentialGuard).requirePendingTotp(user, "123456");
        order.verify(twoFactorService).enable(user);
        assertThat(response.getAccessToken()).isEqualTo("new-access");
        assertThat(response.getBackupCodes()).containsExactly("AAAA-BBBB-CCCC");
        assertThat(response.toString()).doesNotContain("AAAA");
        verify(userService).revokeAllSessions(1L);
    }

    @Test
    void totpEnable_rejectedCredentials_leaveTotpOff() throws Exception {
        activeAccessToken();
        doThrow(new CredentialsRejectedException(GenericExceptionMessages.INVALID_TOTP_CODE)).when(credentialGuard).requirePendingTotp(user, "123456");

        assertThatThrownBy(() -> service.verifyAndEnableTotp(request, setupRequest())).isInstanceOf(CredentialsRejectedException.class);
        verify(twoFactorService, never()).enable(any());
        verify(jwtService, never()).generateToken(any());
    }

    @Test
    void totpLogin_withValidCode_issuesTokens() throws Exception {
        user.setTotpEnabled(true);

        when(credentialGuard.login("alice", "secret", "device")).thenReturn(user);
        AuthenticationResponse response = service.verifyTotp(TotpVerificationRequest.builder()
                .username("alice").password("secret").verificationCode("123456").deviceToken("device").build());

        verify(credentialGuard).requireSecondFactorForLogin(user, "123456", "device");
        assertThat(response.getAccessToken()).isEqualTo("new-access");
        assertThat(response.getRefreshToken()).isEqualTo("new-refresh");
    }

    @Test
    void totpLogin_withWrongCode_isRejected_withoutTokens() throws Exception {
        user.setTotpEnabled(true);
        doThrow(new CredentialsRejectedException(GenericExceptionMessages.INVALID_TOTP_CODE)).when(credentialGuard).requireSecondFactorForLogin(user, "000000", null);

        assertThatThrownBy(() -> service.verifyTotp(TotpVerificationRequest.builder()
                .username("alice").password("secret").verificationCode("000000").build()))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.INVALID_TOTP_CODE));
        verify(jwtService, never()).generateToken(any());
    }

    // The password is checked before the code, so a code alone never logs anyone in
    @Test
    void totpLogin_withWrongPassword_isRejectedBeforeCheckingTheCode() throws Exception {
        assertThatThrownBy(() -> service.verifyTotp(TotpVerificationRequest.builder()
                .username("alice").password("wrong").verificationCode("123456").build()))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.BAD_USERNAME_OR_PASSWORD));
        verify(credentialGuard, never()).requireSecondFactorForLogin(any(), any(), any());
    }

    // Regression for SEC-04: disabling asked only for a code
    @Test
    void totpDisable_checksPasswordAndCode_thenTurnsItOff() throws Exception {
        activeAccessToken();
        user.setTotpEnabled(true);

        service.disableTotp(request, reauthenticationRequest());

        var order = inOrder(credentialGuard, twoFactorService);
        order.verify(credentialGuard).requirePassword(user, "secret");
        order.verify(credentialGuard).requireSecondFactor(user, "123456");
        order.verify(twoFactorService).disable(user);
    }

    @Test
    void totpDisable_withWrongPassword_keepsTotpOn() throws Exception {
        activeAccessToken();
        user.setTotpEnabled(true);
        doThrow(new CredentialsRejectedException(GenericExceptionMessages.WRONG_PASSWORD)).when(credentialGuard).requirePassword(user, "secret");

        assertThatThrownBy(() -> service.disableTotp(request, reauthenticationRequest())).isInstanceOf(CredentialsRejectedException.class);
        verify(twoFactorService, never()).disable(any());
    }

    @Test
    void backupCodes_whileTotpIsOff_areRefused() {
        activeAccessToken();

        assertThatThrownBy(() -> service.regenerateBackupCodes(request, reauthenticationRequest()))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.TOTP_NOT_ENABLED));
        verifyNoInteractions(backupCodeService);
    }

    // --- bearer token edge cases ---

    @Test
    void headerWithoutBearerPrefix_isRejected() {
        MockHttpServletRequest basic = new MockHttpServletRequest();
        basic.addHeader("Authorization", "Basic " + TOKEN);

        assertThatThrownBy(() -> service.refreshToken(basic))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.AUTHORIZATION_HEADER_MISSING));
        verify(jwtService, never()).parseClaims(any());
    }

    @Test
    void malformedToken_mapsToJwtNotValid() {
        when(jwtService.parseClaims(TOKEN)).thenThrow(new io.jsonwebtoken.MalformedJwtException("garbage"));

        assertThatThrownBy(() -> service.refreshToken(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.JWT_NOT_VALID));
    }

    @Test
    void tokenWithoutSubject_isRejected() {
        when(claims.getSubject()).thenReturn(null);

        assertThatThrownBy(() -> service.refreshToken(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.JWT_SUBJECT_MISSING));
    }

    // e.g. the row's owner was renamed / anonymized since the token was issued
    @Test
    void storedTokenWhoseClaimsDontMatchItsOwner_isRejected() {
        when(claims.get(JwtService.TOKEN_TYPE_CLAIM, String.class)).thenReturn(JwtService.REFRESH_TOKEN_TYPE);
        when(userTokenRepository.findByToken(TOKEN)).thenReturn(Optional.of(storedToken(TokenType.REFRESH, false)));
        when(jwtService.isTokenValid(claims, user)).thenReturn(false);

        assertThatThrownBy(() -> service.refreshToken(request))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.JWT_NOT_VALID));
        verify(jwtService, never()).generateToken(any());
    }
}
