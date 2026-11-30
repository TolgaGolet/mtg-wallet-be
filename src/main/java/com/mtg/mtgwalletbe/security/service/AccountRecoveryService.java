package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.config.FrontendProperties;
import com.mtg.mtgwalletbe.entity.AccountRecoveryCancelToken;
import com.mtg.mtgwalletbe.entity.AccountRecoveryToken;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.exception.CredentialsRejectedException;
import com.mtg.mtgwalletbe.exception.MtgWalletGenericException;
import com.mtg.mtgwalletbe.exception.enums.GenericExceptionMessages;
import com.mtg.mtgwalletbe.repository.AccountRecoveryCancelTokenRepository;
import com.mtg.mtgwalletbe.repository.AccountRecoveryTokenRepository;
import com.mtg.mtgwalletbe.security.api.request.AccountRecoveryInitRequest;
import com.mtg.mtgwalletbe.security.audit.SecurityAuditService;
import com.mtg.mtgwalletbe.security.audit.SecurityEventType;
import com.mtg.mtgwalletbe.security.service.MailThrottleService.Purpose;
import com.mtg.mtgwalletbe.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * For a user without authenticator and backup codes: password + emailed link schedule the removal of two-factor
 * authentication. The waiting period and the notice give the real owner time to cancel, since someone who controls
 * the mailbox could otherwise remove it within minutes. TwoFactorService.isRequired applies it once due.
 */
@Profile("!disabled-security") // needs AuthenticationService, which only exists with security enabled
@Service
@RequiredArgsConstructor
@Transactional(noRollbackFor = CredentialsRejectedException.class)
public class AccountRecoveryService {
    private final AccountRecoveryTokenRepository accountRecoveryTokenRepository;
    private final AccountRecoveryCancelTokenRepository cancelTokenRepository;
    private final AuthenticationService authenticationService;
    private final OneTimeTokenService oneTimeTokenService;
    private final MailThrottleService mailThrottleService;
    private final TwoFactorService twoFactorService;
    private final UserService userService;
    private final TrustedDeviceService trustedDeviceService;
    private final SecurityAuditService audit;
    private final FrontendProperties frontendProperties;

    private static final int TOKEN_EXPIRATION_MINUTES = 10;
    public static final int WAITING_PERIOD_HOURS = 72;

    public void initiateAccountRecovery(AccountRecoveryInitRequest request) throws MtgWalletGenericException {
        WalletUser user = authenticationService.authenticateUser(request.getUsername(), request.getPassword(), request.getDeviceToken());
        if (!twoFactorService.isRequired(user) || user.getTwoFactorRemovalAt() != null
                || !mailThrottleService.tryAcquire(user, Purpose.RECOVERY)) {
            return; // nothing to remove, already scheduled, or a link was just sent
        }
        String token = oneTimeTokenService.issue(accountRecoveryTokenRepository, AccountRecoveryToken::new,
                user, Duration.ofMinutes(TOKEN_EXPIRATION_MINUTES));
        String recoveryUrl = frontendProperties.url() + "/recover-account/" + token;
        String emailContent = String.format("""
                <p>You have requested to recover your account. <b>This will disable your two factor authentication after %d hours.</b> You should enable it again once you login for your security.</p>
                <p>Please click the link below to proceed:</p>
                <p><a href="%s">Recover Account</a></p>
                <p>This link will expire in %d minutes.</p>
                <p><b>If you did not request this account recovery, change your password immediately through the "Forgot Password?" page.</b></p>
                """, WAITING_PERIOD_HOURS, recoveryUrl, TOKEN_EXPIRATION_MINUTES);
        oneTimeTokenService.sendAfterCommit(user.getEmail(), "Account Recovery Request", emailContent);
        audit.success(SecurityEventType.RECOVERY_REQUESTED, user.getId());
    }

    public void recoverAccount(String token) throws MtgWalletGenericException {
        WalletUser user = oneTimeTokenService.consume(accountRecoveryTokenRepository, token,
                GenericExceptionMessages.INVALID_ACCOUNT_RECOVERY_TOKEN, GenericExceptionMessages.EXPIRED_ACCOUNT_RECOVERY_TOKEN).getUser();
        if (!twoFactorService.isRequired(user) || user.getTwoFactorRemovalAt() != null) {
            return;
        }
        user.setTwoFactorRemovalAt(LocalDateTime.now().plusHours(WAITING_PERIOD_HOURS)); // managed: dirty checking saves it
        userService.revokeAllSessions(user.getId());
        String cancelToken = oneTimeTokenService.issue(cancelTokenRepository, AccountRecoveryCancelToken::new,
                user, Duration.ofHours(WAITING_PERIOD_HOURS));
        oneTimeTokenService.sendAfterCommit(user.getEmail(), "Two-Factor Authentication Will Be Disabled", """
                <p>Two-factor authentication will be turned off for your account in %d hours. Signing in with an authenticator or backup code before then cancels it.</p>
                <p>If this wasn't you, click the link below to keep it on, then set a new password through the "Forgot Password?" page:</p>
                <p><a href="%s">Keep two-factor authentication on</a></p>
                """.formatted(WAITING_PERIOD_HOURS, frontendProperties.url() + "/cancel-recovery/" + cancelToken));
        audit.success(SecurityEventType.RECOVERY_SCHEDULED, user.getId());
    }

    /** @return the username */
    public String cancelRecovery(String token) throws MtgWalletGenericException {
        WalletUser user = oneTimeTokenService.consume(cancelTokenRepository, token,
                GenericExceptionMessages.INVALID_RECOVERY_CANCEL_TOKEN, GenericExceptionMessages.EXPIRED_RECOVERY_CANCEL_TOKEN).getUser();
        oneTimeTokenService.deleteAllOf(accountRecoveryTokenRepository, user);
        user.setTwoFactorRemovalAt(null);
        trustedDeviceService.revokeAll(user);
        userService.revokeAllSessions(user.getId()); // the sessions without a device
        audit.success(SecurityEventType.RECOVERY_CANCELLED, user.getId());
        return user.getUsername();
    }
}
