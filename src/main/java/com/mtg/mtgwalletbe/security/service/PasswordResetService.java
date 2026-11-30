package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.security.api.response.PasswordResetResponse;
import com.mtg.mtgwalletbe.config.FrontendProperties;
import com.mtg.mtgwalletbe.entity.PasswordResetToken;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.exception.CredentialsRejectedException;
import com.mtg.mtgwalletbe.exception.MtgWalletGenericException;
import com.mtg.mtgwalletbe.exception.enums.GenericExceptionMessages;
import com.mtg.mtgwalletbe.repository.PasswordResetTokenRepository;
import com.mtg.mtgwalletbe.repository.WalletUserRepository;
import com.mtg.mtgwalletbe.security.audit.SecurityAuditService;
import com.mtg.mtgwalletbe.security.audit.SecurityEventType;
import com.mtg.mtgwalletbe.security.service.MailThrottleService.Purpose;
import com.mtg.mtgwalletbe.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;

@Service
@RequiredArgsConstructor
@Transactional(noRollbackFor = CredentialsRejectedException.class)
public class PasswordResetService {
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final WalletUserRepository userRepository;
    private final OneTimeTokenService oneTimeTokenService;
    private final MailThrottleService mailThrottleService;
    private final EmailVerificationService emailVerificationService;
    private final CredentialGuard credentialGuard;
    private final TwoFactorService twoFactorService;
    private final TrustedDeviceService trustedDeviceService;
    private final UserService userService;
    private final SecurityAuditService audit;
    private final FrontendProperties frontendProperties;

    private static final int TOKEN_EXPIRATION_MINUTES = 15;

    /**
     * Silent for unknown emails, so the endpoint doesn't reveal which addresses are registered. An unverified address
     * gets a verification link instead: only a proven one may reset the password.
     */
    public void initiatePasswordReset(String email) {
        WalletUser user = userRepository.findByEmail(email).orElse(null);
        if (user == null) {
            return;
        }
        if (!user.hasVerifiedEmail()) {
            emailVerificationService.createVerificationToken(user);
            return;
        }
        if (!mailThrottleService.tryAcquire(user, Purpose.PASSWORD_RESET)) {
            return; // the link sent a moment ago still works
        }
        if (!userRepository.existsByIdAndEmail(user.getId(), email)) {
            return; // changed until tryAcquire locked the row: no link for an address that isn't theirs any more
        }
        String token = oneTimeTokenService.issue(passwordResetTokenRepository, PasswordResetToken::new,
                user, Duration.ofMinutes(TOKEN_EXPIRATION_MINUTES));
        String resetUrl = frontendProperties.url() + "/reset-password/" + token;
        String emailContent = String.format("""
                <p>You have requested to reset your password. Please click the link below to proceed:</p>
                <p><a href="%s">Reset Password</a></p>
                <p>This link will expire in %d minutes.</p>
                <p>If you did not request this password reset, please ignore this email.</p>
                """, resetUrl, TOKEN_EXPIRATION_MINUTES);
        oneTimeTokenService.sendAfterCommit(email, "Password Reset Request", emailContent);
    }

    /**
     * With two-factor authentication on, the mailed link alone isn't enough. The link is used up only on success, so
     * a missing or wrong code can be corrected.
     */
    public PasswordResetResponse resetPassword(String token, String newPassword, String verificationCode) throws MtgWalletGenericException {
        WalletUser user = oneTimeTokenService.peek(passwordResetTokenRepository, token,
                GenericExceptionMessages.INVALID_PASSWORD_RESET_TOKEN, GenericExceptionMessages.EXPIRED_PASSWORD_RESET_TOKEN).getUser();
        if (twoFactorService.isRequired(user)) {
            if (verificationCode == null) {
                throw new MtgWalletGenericException(GenericExceptionMessages.SECOND_FACTOR_REQUIRED);
            }
            credentialGuard.requireSecondFactorForReset(user, verificationCode);
        }
        oneTimeTokenService.consume(passwordResetTokenRepository, token,
                GenericExceptionMessages.INVALID_PASSWORD_RESET_TOKEN, GenericExceptionMessages.EXPIRED_PASSWORD_RESET_TOKEN);
        trustedDeviceService.revokeAll(user); // someone else may be logged in
        userService.replacePassword(user, newPassword);
        audit.success(SecurityEventType.PASSWORD_RESET, user.getId());
        return new PasswordResetResponse(user.getUsername(), trustedDeviceService.trust(user, null).newToken());
    }
}
