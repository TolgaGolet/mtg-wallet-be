package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.config.FrontendProperties;
import com.mtg.mtgwalletbe.entity.EmailChangeCancelToken;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.exception.MtgWalletGenericException;
import com.mtg.mtgwalletbe.exception.enums.GenericExceptionMessages;
import com.mtg.mtgwalletbe.repository.EmailChangeCancelTokenRepository;
import com.mtg.mtgwalletbe.repository.WalletUserRepository;
import com.mtg.mtgwalletbe.security.audit.SecurityAuditService;
import com.mtg.mtgwalletbe.security.audit.SecurityEventType;
import com.mtg.mtgwalletbe.security.service.MailThrottleService.Purpose;
import com.mtg.mtgwalletbe.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;

/**
 * Changing the email address: the current one stays in use until the link mailed to the new one is opened
 * (EmailVerificationService.verifyEmail), and its owner gets a link that undoes the change, also afterwards.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class EmailChangeService {
    private static final Duration CANCEL_PERIOD = Duration.ofDays(7);

    private final EmailChangeCancelTokenRepository cancelTokenRepository;
    private final WalletUserRepository userRepository;
    private final EmailVerificationService emailVerificationService;
    private final EmailAvailability emailAvailability;
    private final MailThrottleService mailThrottleService;
    private final OneTimeTokenService oneTimeTokenService;
    private final EmailedLinkService emailedLinkService;
    private final UserService userService;
    private final TrustedDeviceService trustedDeviceService;
    private final SecurityAuditService audit;
    private final FrontendProperties frontendProperties;

    /**
     * The caller has re-authenticated the user. A taken address behaves the same towards the caller; only its owner
     * is told, so this doesn't reveal which addresses have an account.
     */
    public void request(WalletUser user, String newEmail) throws MtgWalletGenericException {
        if (!mailThrottleService.tryAcquire(user, Purpose.EMAIL_CHANGE)) {
            throw new MtgWalletGenericException(GenericExceptionMessages.TOO_MANY_ATTEMPTS);
        }
        emailedLinkService.discardPendingEmailChange(user); // a link mailed to an earlier pending address must not confirm this one
        user.setPendingEmail(newEmail);
        sendNotice(user);
        if (emailAvailability.isTakenByOther(newEmail, user.getId())) {
            notifyOwnerOfTakenAddress(newEmail);
        } else {
            emailVerificationService.sendLink(user, newEmail);
        }
        audit.success(SecurityEventType.EMAIL_CHANGE_REQUESTED, user.getId());
    }

    /**
     * A live token is never replaced by one for a later address: whoever took the account over could otherwise
     * change the address twice and void the owner's link.
     */
    private void sendNotice(WalletUser user) {
        List<EmailChangeCancelToken> existing = cancelTokenRepository.findAllByUser(user);
        boolean ownerKeepsEarlierLink = existing.stream()
                .anyMatch(token -> !token.isExpired() && !token.getPreviousEmail().equals(user.getEmail()));
        String cancel = "";
        if (!ownerKeepsEarlierLink) {
            String token = oneTimeTokenService.issue(cancelTokenRepository, () -> {
                EmailChangeCancelToken cancelToken = new EmailChangeCancelToken();
                cancelToken.setPreviousEmail(user.getEmail());
                return cancelToken;
            }, user, CANCEL_PERIOD);
            cancel = """
                    <p>If this wasn't you, click the link below to undo the change and sign out every device, then set a new password through the "Forgot Password?" page:</p>
                    <p><a href="%s">This wasn't me</a></p>
                    <p>This link will expire in %d days.</p>
                    """.formatted(frontendProperties.url() + "/cancel-email-change/" + token, CANCEL_PERIOD.toDays());
        }
        oneTimeTokenService.sendAfterCommit(user.getEmail(), "Your Email Address Is Being Changed", """
                <p>Someone asked to change the email address of your account. It changes once the new address is confirmed.</p>
                %s
                """.formatted(cancel.isEmpty()
                ? "<p><b>If this wasn't you, change your password through the \"Forgot Password?\" page.</b></p>" : cancel));
    }

    /** Tells the account behind an address that someone tried to use it (here or at sign-up). */
    public void notifyOwnerOfTakenAddress(String email) {
        userRepository.findByEmail(email)
                .filter(owner -> mailThrottleService.tryAcquire(owner, Purpose.ADDRESS_TAKEN))
                .ifPresent(owner -> oneTimeTokenService.sendAfterCommit(email, "You Already Have an Account", """
                        <p>Someone tried to use this email address for an account, but it already belongs to one.</p>
                        <p>If this was you, sign in to that account, or use the "Forgot Password?" page.</p>
                        <p>If it wasn't you, you can ignore this email. Nothing has changed.</p>
                        """));
    }

    /** @return the username */
    public String cancel(String token) throws MtgWalletGenericException {
        EmailChangeCancelToken stored = oneTimeTokenService.consume(cancelTokenRepository, token,
                GenericExceptionMessages.INVALID_EMAIL_CHANGE_CANCEL_TOKEN, GenericExceptionMessages.EXPIRED_EMAIL_CHANGE_CANCEL_TOKEN);
        WalletUser user = stored.getUser();
        emailedLinkService.discardPendingEmailChange(user);
        emailedLinkService.discardAccessLinks(user); // they may have gone to the intruder's address
        if (!stored.getPreviousEmail().equals(user.getEmail())) {
            user.setEmail(stored.getPreviousEmail()); // free: a live token reserves it (EmailAvailability)
            user.setIsEmailVerified(Boolean.TRUE); // opening the link proves the address
        }
        trustedDeviceService.revokeAll(user);
        userService.revokeAllSessions(user.getId()); // the sessions without a device
        audit.success(SecurityEventType.EMAIL_CHANGE_CANCELLED, user.getId());
        return user.getUsername();
    }
}
