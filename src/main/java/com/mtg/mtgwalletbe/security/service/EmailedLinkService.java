package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.repository.AccountRecoveryTokenRepository;
import com.mtg.mtgwalletbe.repository.EmailVerificationTokenRepository;
import com.mtg.mtgwalletbe.repository.PasswordResetTokenRepository;
import com.mtg.mtgwalletbe.repository.WalletUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Voids emailed links that must not outlive a change of password or email address. The cancel links aren't among
 * them: they are the owner's way back.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class EmailedLinkService {
    private final EmailVerificationTokenRepository verificationTokenRepository;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final AccountRecoveryTokenRepository recoveryTokenRepository;
    private final WalletUserRepository userRepository;
    private final OneTimeTokenService oneTimeTokenService;

    /** Drops an email change that isn't confirmed yet, together with its link. */
    public void discardPendingEmailChange(WalletUser user) {
        user.setPendingEmail(null);
        oneTimeTokenService.deleteAllOf(verificationTokenRepository, user);
    }

    /** Voids the links that give access to the account: whoever reads the address they went to may be an intruder. */
    public void discardAccessLinks(WalletUser user) {
        userRepository.findByIdForUpdate(user.getId()); // a link being issued right now is either seen here or not issued
        oneTimeTokenService.deleteAllOf(passwordResetTokenRepository, user);
        oneTimeTokenService.deleteAllOf(recoveryTokenRepository, user);
    }
}
