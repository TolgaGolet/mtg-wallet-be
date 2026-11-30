package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.repository.AccountRecoveryCancelTokenRepository;
import com.mtg.mtgwalletbe.security.audit.SecurityAuditService;
import com.mtg.mtgwalletbe.security.audit.SecurityEventType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/** Turns two-factor authentication on and off, always with everything that belongs to it. */
@Service
@RequiredArgsConstructor
@Transactional
public class TwoFactorService {
    private final BackupCodeService backupCodeService;
    private final OneTimeTokenService oneTimeTokenService;
    private final AccountRecoveryCancelTokenRepository cancelTokenRepository;
    private final SecurityAuditService audit;

    /** @return the new backup codes */
    public List<String> enable(WalletUser user) {
        user.setTotpSecret(user.getPendingTotpSecret());
        user.setPendingTotpSecret(null);
        user.setTwoFactorRemovalAt(null);
        user.setTotpEnabled(Boolean.TRUE);
        audit.success(SecurityEventType.TWO_FACTOR_ENABLED, user.getId());
        notify(user, "Two-Factor Authentication Enabled", "on");
        return backupCodeService.regenerate(user);
    }

    public void disable(WalletUser user) {
        user.clearTwoFactor();
        backupCodeService.deleteAll(user);
        oneTimeTokenService.deleteAllOf(cancelTokenRepository, user);
        audit.success(SecurityEventType.TWO_FACTOR_DISABLED, user.getId());
        notify(user, "Two-Factor Authentication Disabled", "off");
    }

    /** Whether a second factor is needed now; a removal scheduled by account recovery takes effect here once due. */
    public boolean isRequired(WalletUser user) {
        if (Boolean.TRUE.equals(user.getTotpEnabled()) && user.getTwoFactorRemovalAt() != null
                && !user.getTwoFactorRemovalAt().isAfter(LocalDateTime.now())) {
            audit.success(SecurityEventType.RECOVERY_APPLIED, user.getId());
            disable(user);
        }
        return Boolean.TRUE.equals(user.getTotpEnabled());
    }

    private void notify(WalletUser user, String subject, String state) {
        oneTimeTokenService.sendAfterCommit(user.getEmail(), subject, """
                <p>Two-factor authentication was turned %s for your account.</p>
                <p><b>If this wasn't you, change your password immediately through the "Forgot Password?" page.</b></p>
                """.formatted(state));
    }
}
