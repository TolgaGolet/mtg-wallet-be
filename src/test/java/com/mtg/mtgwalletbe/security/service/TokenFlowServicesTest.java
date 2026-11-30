package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.config.FrontendProperties;
import com.mtg.mtgwalletbe.entity.AccountRecoveryToken;
import com.mtg.mtgwalletbe.entity.EmailVerificationToken;
import com.mtg.mtgwalletbe.entity.PasswordResetToken;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.exception.MtgWalletGenericException;
import com.mtg.mtgwalletbe.exception.enums.GenericExceptionMessages;
import com.mtg.mtgwalletbe.repository.AccountRecoveryTokenRepository;
import com.mtg.mtgwalletbe.repository.EmailVerificationTokenRepository;
import com.mtg.mtgwalletbe.repository.PasswordResetTokenRepository;
import com.mtg.mtgwalletbe.repository.WalletUserRepository;
import com.mtg.mtgwalletbe.security.api.request.AccountRecoveryInitRequest;
import com.mtg.mtgwalletbe.service.DefaultDataService;
import com.mtg.mtgwalletbe.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

// F7: the three emailed-token flows had no tests (expiry and single use come from OneTimeTokenService)
class TokenFlowServicesTest {

    private final OneTimeTokenService tokens = mock(OneTimeTokenService.class);
    private final UserService userService = mock(UserService.class);
    private final MailThrottleService throttle = mock(MailThrottleService.class);
    private final EmailAvailability availability = mock(EmailAvailability.class);
    private final EmailVerificationService emailVerification = mock(EmailVerificationService.class);
    private final EmailedLinkService links = mock(EmailedLinkService.class);
    private final TrustedDeviceService devices = mock(TrustedDeviceService.class);
    private final CredentialGuard guard = mock(CredentialGuard.class);
    private final TwoFactorService twoFactor = mock(TwoFactorService.class);
    private final com.mtg.mtgwalletbe.security.audit.SecurityAuditService audit = mock(com.mtg.mtgwalletbe.security.audit.SecurityAuditService.class);
    private final com.mtg.mtgwalletbe.repository.AccountRecoveryCancelTokenRepository cancelRepository = mock(com.mtg.mtgwalletbe.repository.AccountRecoveryCancelTokenRepository.class);
    private WalletUser user;

    @BeforeEach
    void setUp() {
        user = WalletUser.builder().id(1L).email("a@example.com").password("old").isEmailVerified(false).totpEnabled(true).build();
        when(tokens.issue(any(), any(), any(), any())).thenReturn("tok");
        when(devices.trust(any(), any())).thenReturn(new TrustedDeviceService.Trusted(new com.mtg.mtgwalletbe.entity.TrustedDevice(), "device"));
        when(throttle.tryAcquire(any(), any())).thenReturn(true);
        when(userRepository.existsByIdAndEmail(1L, "a@example.com")).thenReturn(true);
    }

    private static final FrontendProperties FRONTEND = new FrontendProperties("https://app.example");

    private String sentHtml(String to, String subject) {
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(tokens).sendAfterCommit(eq(to), eq(subject), html.capture());
        return html.getValue();
    }

    // ---- password reset ----

    private final PasswordResetTokenRepository resetRepository = mock(PasswordResetTokenRepository.class);
    private final WalletUserRepository userRepository = mock(WalletUserRepository.class);

    private PasswordResetService passwordResetService() {
        return new PasswordResetService(resetRepository, userRepository, tokens, throttle, emailVerification, guard, twoFactor, devices, userService, audit, FRONTEND);
    }

    @Test
    void initiatePasswordReset_issues15MinuteToken_andMailsTheLink() {
        user.setIsEmailVerified(true);
        when(userRepository.findByEmail("a@example.com")).thenReturn(Optional.of(user));

        passwordResetService().initiatePasswordReset("a@example.com");

        verify(tokens).issue(eq(resetRepository), any(), eq(user), eq(Duration.ofMinutes(15)));
        assertThat(sentHtml("a@example.com", "Password Reset Request")).contains("https://app.example/reset-password/tok");
    }

    @Test
    void initiatePasswordReset_unknownEmail_isSilent() {
        when(userRepository.findByEmail("x@example.com")).thenReturn(Optional.empty());

        passwordResetService().initiatePasswordReset("x@example.com");

        verifyNoInteractions(tokens);
    }

    // Regression for F9: a reset left every existing session valid
    @Test
    void resetPassword_replacesPassword_whichRevokesAllSessions() throws Exception {
        PasswordResetToken stored = new PasswordResetToken();
        stored.setUser(user);
        when(tokens.peek(eq(resetRepository), eq("tok"), any(), any())).thenReturn(stored);

        passwordResetService().resetPassword("tok", "New1!pass", null);

        verify(userService).replacePassword(user, "New1!pass");
    }

    @Test
    void resetPassword_invalidToken_changesNothing() throws Exception {
        when(tokens.peek(eq(resetRepository), eq("bad"), any(), any()))
                .thenThrow(new MtgWalletGenericException(GenericExceptionMessages.INVALID_PASSWORD_RESET_TOKEN));

        assertThatThrownBy(() -> passwordResetService().resetPassword("bad", "New1!pass", null))
                .isInstanceOf(MtgWalletGenericException.class);
        assertThat(user.getPassword()).isEqualTo("old");
        verifyNoInteractions(userService);
    }

    // Regression for SEC-01: a reset link went to an address nobody had proven
    @Test
    void initiatePasswordReset_unverifiedEmail_getsAVerificationLinkInstead() {
        when(userRepository.findByEmail("a@example.com")).thenReturn(Optional.of(user));

        passwordResetService().initiatePasswordReset("a@example.com");

        verify(emailVerification).createVerificationToken(user);
        verifyNoInteractions(tokens);
    }

    // Regression for SEC-06: every call sent another email
    @Test
    void initiatePasswordReset_withinTheCooldown_sendsNothing_andKeepsTheEarlierLink() {
        user.setIsEmailVerified(true);
        when(userRepository.findByEmail("a@example.com")).thenReturn(Optional.of(user));
        when(throttle.tryAcquire(user, MailThrottleService.Purpose.PASSWORD_RESET)).thenReturn(false);

        passwordResetService().initiatePasswordReset("a@example.com");

        verifyNoInteractions(tokens);
    }

    // A request racing an undo read the intruder's address, then waited for the row lock
    @Test
    void initiatePasswordReset_addressChangedMeanwhile_issuesNoLink() {
        user.setIsEmailVerified(true);
        when(userRepository.findByEmail("a@example.com")).thenReturn(Optional.of(user));
        when(userRepository.existsByIdAndEmail(1L, "a@example.com")).thenReturn(false);

        passwordResetService().initiatePasswordReset("a@example.com");

        verifyNoInteractions(tokens);
    }

    // Regression for SEC-02: the mailed link alone was enough although 2FA was on
    @Test
    void resetPassword_with2faAndNoCode_asksForIt_withoutUsingTheLink() throws Exception {
        PasswordResetToken stored = new PasswordResetToken();
        stored.setUser(user);
        when(tokens.peek(eq(resetRepository), eq("tok"), any(), any())).thenReturn(stored);
        when(twoFactor.isRequired(user)).thenReturn(true);

        assertThatThrownBy(() -> passwordResetService().resetPassword("tok", "New1!pass", null))
                .isInstanceOfSatisfying(MtgWalletGenericException.class,
                        e -> assertThat(e.getError()).isEqualTo(GenericExceptionMessages.SECOND_FACTOR_REQUIRED));
        verify(tokens, org.mockito.Mockito.never()).consume(any(), any(), any(), any());
        verifyNoInteractions(userService);
    }

    // ---- email verification ----

    private final EmailVerificationTokenRepository verificationRepository = mock(EmailVerificationTokenRepository.class);
    private final DefaultDataService defaultDataService = mock(DefaultDataService.class);

    private EmailVerificationService emailVerificationService() {
        return new EmailVerificationService(verificationRepository, userRepository, tokens, links, throttle, availability, defaultDataService, audit, FRONTEND);
    }

    @Test
    void createVerificationToken_issues24HourToken_andMailsTheLink() {
        emailVerificationService().createVerificationToken(user);

        verify(tokens).issue(eq(verificationRepository), any(), eq(user), eq(Duration.ofHours(24)));
        assertThat(sentHtml("a@example.com", "Verify Your Email Address")).contains("https://app.example/verify-email/tok");
    }

    @Test
    void verifyEmail_marksTheTokenOwnerVerified() throws Exception {
        EmailVerificationToken stored = new EmailVerificationToken();
        stored.setUser(user);
        when(tokens.consume(eq(verificationRepository), eq("tok"),
                eq(GenericExceptionMessages.INVALID_EMAIL_VERIFICATION_TOKEN), eq(GenericExceptionMessages.EXPIRED_EMAIL_VERIFICATION_TOKEN)))
                .thenReturn(stored);

        emailVerificationService().verifyEmail("tok");

        assertThat(user.getIsEmailVerified()).isTrue();
    }

    // The frontend used to call POST /user/create-defaults after every login (F14)
    @Test
    void verifyEmail_createsTheNewUsersDefaults() throws Exception {
        EmailVerificationToken stored = new EmailVerificationToken();
        stored.setUser(user);
        when(tokens.consume(eq(verificationRepository), eq("tok"),
                eq(GenericExceptionMessages.INVALID_EMAIL_VERIFICATION_TOKEN), eq(GenericExceptionMessages.EXPIRED_EMAIL_VERIFICATION_TOKEN)))
                .thenReturn(stored);

        emailVerificationService().verifyEmail("tok");

        verify(defaultDataService).createDefaultsFor(user);
    }

    @Test
    void verifyEmail_withAnInvalidTokenCreatesNoDefaults() throws Exception {
        when(tokens.consume(eq(verificationRepository), eq("bad"), any(), any()))
                .thenThrow(new MtgWalletGenericException(GenericExceptionMessages.INVALID_EMAIL_VERIFICATION_TOKEN));

        assertThatThrownBy(() -> emailVerificationService().verifyEmail("bad"))
                .isInstanceOf(MtgWalletGenericException.class);
        verifyNoInteractions(defaultDataService);
    }

    // ---- account recovery ----

    private final AccountRecoveryTokenRepository recoveryRepository = mock(AccountRecoveryTokenRepository.class);
    private final AuthenticationService authenticationService = mock(AuthenticationService.class);

    private AccountRecoveryService accountRecoveryService() {
        return new AccountRecoveryService(recoveryRepository, cancelRepository, authenticationService, tokens, throttle, twoFactor, userService, devices, audit, FRONTEND);
    }

    @Test
    void initiateAccountRecovery_requiresCredentials() throws Exception {
        when(authenticationService.authenticateUser("alice", "wrong", null))
                .thenThrow(new MtgWalletGenericException(GenericExceptionMessages.BAD_USERNAME_OR_PASSWORD));
        AccountRecoveryInitRequest request = new AccountRecoveryInitRequest();
        request.setUsername("alice");
        request.setPassword("wrong");

        assertThatThrownBy(() -> accountRecoveryService().initiateAccountRecovery(request))
                .isInstanceOf(MtgWalletGenericException.class);
        verifyNoInteractions(tokens);
    }

    @Test
    void initiateAccountRecovery_issues10MinuteToken_andMailsTheLink() throws Exception {
        when(authenticationService.authenticateUser("alice", "pw", null)).thenReturn(user);
        when(twoFactor.isRequired(user)).thenReturn(true);
        AccountRecoveryInitRequest request = new AccountRecoveryInitRequest();
        request.setUsername("alice");
        request.setPassword("pw");

        accountRecoveryService().initiateAccountRecovery(request);

        verify(tokens).issue(eq(recoveryRepository), any(), eq(user), eq(Duration.ofMinutes(10)));
        assertThat(sentHtml("a@example.com", "Account Recovery Request")).contains("https://app.example/recover-account/tok");
    }

    // Regression for SEC-02: the link turned 2FA off at once
    @Test
    void recoverAccount_onlySchedulesTheRemoval_andRevokesSessions() throws Exception {
        AccountRecoveryToken stored = new AccountRecoveryToken();
        stored.setUser(user);
        when(tokens.consume(eq(recoveryRepository), eq("tok"), any(), any())).thenReturn(stored);
        when(twoFactor.isRequired(user)).thenReturn(true);

        accountRecoveryService().recoverAccount("tok");

        assertThat(user.getTotpEnabled()).isTrue();
        assertThat(user.getTwoFactorRemovalAt()).isAfter(java.time.LocalDateTime.now().plusHours(71));
        verify(userService).revokeAllSessions(1L);
        assertThat(sentHtml("a@example.com", "Two-Factor Authentication Will Be Disabled")).contains("https://app.example/cancel-recovery/tok");
    }
}
