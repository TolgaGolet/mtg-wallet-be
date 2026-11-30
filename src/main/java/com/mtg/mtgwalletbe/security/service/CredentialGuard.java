package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.security.service.MailThrottleService.Purpose;
import com.mtg.mtgwalletbe.entity.TrustedDevice;
import com.mtg.mtgwalletbe.entity.AttemptCounter;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.exception.CredentialsRejectedException;
import com.mtg.mtgwalletbe.exception.enums.GenericExceptionMessages;
import com.mtg.mtgwalletbe.repository.WalletUserRepository;
import com.mtg.mtgwalletbe.security.audit.SecurityAuditService;
import com.mtg.mtgwalletbe.security.audit.SecurityEventType;
import jakarta.persistence.EntityManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * The only place that checks a password or a second factor, so every path counts towards the same per-account
 * limits (AttemptCounter). Rejections throw CredentialsRejectedException, which
 * must not roll back (see there). The user row is locked while checking, so parallel guesses can't outrun the counter.
 */
@Service
@Transactional(noRollbackFor = CredentialsRejectedException.class)
public class CredentialGuard {
    private final WalletUserRepository userRepository;
    private final EntityManager entityManager;
    private final PasswordEncoder passwordEncoder;
    private final TotpService totpService;
    private final BackupCodeService backupCodeService;
    private final TrustedDeviceService trustedDeviceService;
    private final OneTimeTokenService oneTimeTokenService;
    private final MailThrottleService mailThrottleService;
    private final SecurityAuditService audit;
    private final String dummyHash;

    public CredentialGuard(WalletUserRepository userRepository, EntityManager entityManager, PasswordEncoder passwordEncoder,
                           TotpService totpService, BackupCodeService backupCodeService,
                           TrustedDeviceService trustedDeviceService, OneTimeTokenService oneTimeTokenService,
                           MailThrottleService mailThrottleService, SecurityAuditService audit) {
        this.userRepository = userRepository;
        this.entityManager = entityManager;
        this.passwordEncoder = passwordEncoder;
        this.totpService = totpService;
        this.backupCodeService = backupCodeService;
        this.trustedDeviceService = trustedDeviceService;
        this.oneTimeTokenService = oneTimeTokenService;
        this.mailThrottleService = mailThrottleService;
        this.audit = audit;
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    /**
     * Username + password. Unknown user, wrong password and locked account all answer the same after the same
     * hashing work, so the answer doesn't reveal whether the account exists.
     * A trusted device has its own counter: others guessing at the account can't lock its owner out there.
     */
    public WalletUser login(String username, String password, String deviceToken) throws CredentialsRejectedException {
        Optional<WalletUser> found = userRepository.findByUsername(username);
        if (found.isEmpty()) {
            passwordEncoder.matches(password, dummyHash);
            audit.failure(SecurityEventType.LOGIN, null);
            throw new CredentialsRejectedException(GenericExceptionMessages.BAD_USERNAME_OR_PASSWORD);
        }
        WalletUser user = found.get();
        lock(user);
        AttemptCounter attempts = trustedDeviceService.find(user.getId(), deviceToken)
                .map(TrustedDevice::getAttempts)
                .orElseGet(user::getLoginAttempts);
        if (!passwordMatches(user, password, attempts, Purpose.LOGIN_LOCKED)) {
            audit.failure(SecurityEventType.LOGIN, user.getId());
            throw new CredentialsRejectedException(GenericExceptionMessages.BAD_USERNAME_OR_PASSWORD);
        }
        return user;
    }

    /** Re-authentication of a logged-in user, with a counter that needs a session to reach. */
    public void requirePassword(WalletUser user, String password) throws CredentialsRejectedException {
        lock(user);
        boolean locked = user.getReauthAttempts().isLocked();
        if (password == null || !passwordMatches(user, password, user.getReauthAttempts(), Purpose.REAUTH_LOCKED)) {
            audit.failure(SecurityEventType.PASSWORD_CHECK, user.getId());
            throw new CredentialsRejectedException(locked
                    ? GenericExceptionMessages.TOO_MANY_ATTEMPTS : GenericExceptionMessages.WRONG_PASSWORD);
        }
    }

    /** At login. A trusted device has its own counter, as for the password: someone who knows it can't lock the owner out there. */
    public void requireSecondFactorForLogin(WalletUser user, String code, String deviceToken) throws CredentialsRejectedException {
        lock(user);
        requireSecondFactor(user, code, trustedDeviceService.find(user.getId(), deviceToken)
                .map(TrustedDevice::getSecondFactorAttempts)
                .orElseGet(user::getTotpAttempts));
    }

    /** At a password reset, with a counter that needs the mailed link to reach. */
    public void requireSecondFactorForReset(WalletUser user, String code) throws CredentialsRejectedException {
        lock(user);
        requireSecondFactor(user, code, user.getResetTotpAttempts());
    }

    /** Re-authentication of a logged-in user, with a counter that needs a session to reach. */
    public void requireSecondFactor(WalletUser user, String code) throws CredentialsRejectedException {
        lock(user);
        requireSecondFactor(user, code, user.getReauthTotpAttempts());
    }

    /** A TOTP or backup code. Proving possession also cancels a scheduled two-factor removal. The user is locked. */
    private void requireSecondFactor(WalletUser user, String code, AttemptCounter attempts) throws CredentialsRejectedException {
        requireNotLocked(user, attempts);
        boolean isTotp = code != null && code.matches(TotpService.TOTP_REGULAR_EXPRESSION);
        boolean valid = isTotp ? verifyTotp(code, user.getTotpSecret())
                : code != null && backupCodeService.consume(user, code);
        acceptOrReject(user, valid, attempts);
        if (!isTotp) {
            audit.success(SecurityEventType.BACKUP_CODE_USED, user.getId());
        }
        if (user.getTwoFactorRemovalAt() != null) {
            user.setTwoFactorRemovalAt(null);
            audit.success(SecurityEventType.RECOVERY_CANCELLED, user.getId());
        }
    }

    /** A code from the authenticator that is being set up. */
    public void requirePendingTotp(WalletUser user, String code) throws CredentialsRejectedException {
        lock(user);
        requireNotLocked(user, user.getReauthTotpAttempts());
        acceptOrReject(user, verifyTotp(code, user.getPendingTotpSecret()), user.getReauthTotpAttempts());
    }

    private boolean verifyTotp(String code, String secret) {
        return code != null && secret != null && totpService.verifyCode(code, secret);
    }

    /**
     * Locks the row and re-reads it: the instance may have been loaded before another request changed the counters,
     * and a locking query alone returns an already loaded instance unchanged. Flushed first, so nothing is lost.
     */
    private void lock(WalletUser user) {
        entityManager.flush();
        userRepository.findByIdForUpdate(user.getId());
        entityManager.refresh(user);
    }

    private boolean passwordMatches(WalletUser user, String password, AttemptCounter attempts, Purpose lockNotice) {
        boolean matches = passwordEncoder.matches(password, user.getPassword()); // always, for equal timing
        if (attempts.isLocked()) {
            return false; // not counted: guessing on doesn't extend the lock
        }
        if (matches) {
            attempts.reset();
        } else if (attempts.recordFailure()) {
            audit.failure(SecurityEventType.PASSWORD_LOCKED, user.getId());
            notifyLocked(user, "password", lockNotice);
        }
        return matches;
    }

    private void requireNotLocked(WalletUser user, AttemptCounter attempts) throws CredentialsRejectedException {
        if (attempts.isLocked()) {
            audit.failure(SecurityEventType.SECOND_FACTOR_CHECK, user.getId());
            throw new CredentialsRejectedException(GenericExceptionMessages.TOO_MANY_ATTEMPTS);
        }
    }

    private void acceptOrReject(WalletUser user, boolean valid, AttemptCounter attempts) throws CredentialsRejectedException {
        if (valid) {
            attempts.reset();
            return;
        }
        audit.failure(SecurityEventType.SECOND_FACTOR_CHECK, user.getId());
        if (attempts.recordFailure()) {
            audit.failure(SecurityEventType.SECOND_FACTOR_LOCKED, user.getId());
            notifyLocked(user, "two-factor code", Purpose.SECOND_FACTOR_LOCKED);
        }
        throw new CredentialsRejectedException(GenericExceptionMessages.INVALID_TOTP_CODE);
    }

    /** At most one email a day per kind: anyone can trigger a login lock again and again. */
    private void notifyLocked(WalletUser user, String what, Purpose purpose) {
        if (!user.hasVerifiedEmail() // nobody has proven that this address is theirs
                || !mailThrottleService.tryAcquire(user, purpose)) {
            return;
        }
        oneTimeTokenService.sendAfterCommit(user.getEmail(), "Too Many Failed Attempts", """
                <p>Someone entered a wrong %s several times for your account, so it was paused for %d minutes. This can repeat; we send this email at most once a day.</p>
                <p>%s</p>
                """.formatted(what, AttemptCounter.LOCK.toMinutes(), purpose == Purpose.LOGIN_LOCKED
                ? "You can still sign in from browsers you have used before. Anywhere else, reset your password through the \"Forgot Password?\" page."
                : "<b>If this wasn't you, change your password through the \"Forgot Password?\" page.</b>"));
    }
}
