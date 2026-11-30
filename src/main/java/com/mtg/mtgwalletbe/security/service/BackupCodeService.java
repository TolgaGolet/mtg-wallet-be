package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.util.Sha256;
import com.mtg.mtgwalletbe.entity.BackupCode;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.repository.BackupCodeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Backup codes: 60 random bits each, so a plain SHA-256 (no slow hash, no salt) can't be reversed.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class BackupCodeService {
    public static final int CODE_COUNT = 10;
    private static final int CODE_LENGTH = 12;
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // 32 characters, no look-alikes
    private static final SecureRandom RANDOM = new SecureRandom();

    private final BackupCodeRepository repository;

    /** Replaces the user's codes and returns the new ones; this is the only time they are readable. */
    public List<String> regenerate(WalletUser user) {
        repository.deleteAllOfUser(user.getId());
        Set<String> codes = new LinkedHashSet<>();
        while (codes.size() < CODE_COUNT) {
            codes.add(randomCode());
        }
        repository.saveAll(codes.stream().map(code -> new BackupCode(null, user, hash(code))).toList());
        return codes.stream().map(code -> code.substring(0, 4) + "-" + code.substring(4, 8) + "-" + code.substring(8)).toList();
    }

    /** True when the code was one of the user's; it can't be used again. */
    public boolean consume(WalletUser user, String code) {
        return repository.deleteByUserIdAndHash(user.getId(), hash(code)) > 0;
    }

    public void deleteAll(WalletUser user) {
        repository.deleteAllOfUser(user.getId());
    }

    private static String randomCode() {
        StringBuilder code = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    private static String hash(String code) {
        return Sha256.hex(code.replace("-", "").toUpperCase(Locale.ROOT));
    }
}
