package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.config.FrontendProperties;
import com.mtg.mtgwalletbe.entity.EmailVerificationToken;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.exception.MtgWalletGenericException;
import com.mtg.mtgwalletbe.exception.enums.GenericExceptionMessages;
import com.mtg.mtgwalletbe.repository.EmailVerificationTokenRepository;
import com.mtg.mtgwalletbe.repository.WalletUserRepository;
import com.mtg.mtgwalletbe.security.audit.SecurityAuditService;
import com.mtg.mtgwalletbe.security.audit.SecurityEventType;
import com.mtg.mtgwalletbe.security.service.MailThrottleService.Purpose;
import com.mtg.mtgwalletbe.service.DefaultDataService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;

@Service
@RequiredArgsConstructor
@Transactional
public class EmailVerificationService {
    private final EmailVerificationTokenRepository emailVerificationTokenRepository;
    private final WalletUserRepository userRepository;
    private final OneTimeTokenService oneTimeTokenService;
    private final EmailedLinkService emailedLinkService;
    private final MailThrottleService mailThrottleService;
    private final EmailAvailability emailAvailability;
    private final DefaultDataService defaultDataService;
    private final SecurityAuditService audit;
    private final FrontendProperties frontendProperties;
    private static final int TOKEN_EXPIRATION_HOURS = 24;

    /**
     * Mails a link that verifies the user's own address. Throttled: within the cooldown nothing is sent and the
     * earlier link stays valid.
     */
    public void createVerificationToken(WalletUser user) {
        if (mailThrottleService.tryAcquire(user, Purpose.VERIFICATION)) {
            sendLink(user, user.getEmail());
        }
    }

    /** Silent whatever the state, so the public endpoint doesn't reveal which usernames exist or are verified. */
    public void resend(String username) {
        userRepository.findByUsername(username)
                .filter(user -> !user.hasVerifiedEmail())
                .ifPresent(this::createVerificationToken);
    }

    /** Mails a link that verifies this address, the user's own or a new one (EmailChangeService). The caller throttles. */
    void sendLink(WalletUser user, String address) {
        String token = oneTimeTokenService.issue(emailVerificationTokenRepository, () -> {
            EmailVerificationToken verificationToken = new EmailVerificationToken();
            verificationToken.setEmail(address);
            return verificationToken;
        }, user, Duration.ofHours(TOKEN_EXPIRATION_HOURS));
        String verificationUrl = frontendProperties.url() + "/verify-email/" + token;
        String emailContent = String.format("""
                <p>Please click the link below to verify your email address:</p>
                <p><a href="%s">Verify Email</a></p>
                <p>This link will expire in %d hours.</p>
                """, verificationUrl, TOKEN_EXPIRATION_HOURS);
        oneTimeTokenService.sendAfterCommit(address, "Verify Your Email Address", emailContent);
    }

    public void verifyEmail(String token) throws MtgWalletGenericException {
        EmailVerificationToken verificationToken = oneTimeTokenService.consume(emailVerificationTokenRepository, token,
                GenericExceptionMessages.INVALID_EMAIL_VERIFICATION_TOKEN, GenericExceptionMessages.EXPIRED_EMAIL_VERIFICATION_TOKEN);
        WalletUser user = verificationToken.getUser();
        String provenAddress = verificationToken.getEmail() == null ? user.getEmail() : verificationToken.getEmail();
        if (provenAddress.equals(user.getEmail())) {
            user.setIsEmailVerified(Boolean.TRUE); // managed: dirty checking saves it
            audit.success(SecurityEventType.EMAIL_VERIFIED, user.getId());
        } else if (provenAddress.equals(user.getPendingEmail())
                && !emailAvailability.isTakenByOther(provenAddress, user.getId())) {
            emailedLinkService.discardAccessLinks(user); // mailed to the address that is being replaced
            user.setEmail(provenAddress);
            user.setIsEmailVerified(Boolean.TRUE);
            user.setPendingEmail(null);
            audit.success(SecurityEventType.EMAIL_CHANGED, user.getId());
        } else {
            // The change was cancelled or replaced meanwhile, or the address went to someone else
            throw new MtgWalletGenericException(GenericExceptionMessages.INVALID_EMAIL_VERIFICATION_TOKEN);
        }
        // A new user's starter categories and payees, in the same transaction (a no-op once created,
        // e.g. when a changed email is verified)
        defaultDataService.createDefaultsFor(user);
    }
}
