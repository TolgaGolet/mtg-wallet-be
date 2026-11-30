package com.mtg.mtgwalletbe.security.config;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;

import static com.mtg.mtgwalletbe.entity.WalletUser.PASSWORD_MAX_BYTES;

/**
 * bcrypt over the NFC form: operating systems type the same accented letter as different code points. ASCII
 * passwords are unchanged by NFC, so existing hashes stay valid.
 */
public class NfcPasswordEncoder implements PasswordEncoder {
    private final PasswordEncoder delegate = new BCryptPasswordEncoder();

    public static String normalize(CharSequence password) {
        return Normalizer.normalize(password, Normalizer.Form.NFC);
    }

    public static int byteLength(CharSequence password) {
        return normalize(password).getBytes(StandardCharsets.UTF_8).length;
    }

    @Override
    public String encode(CharSequence rawPassword) {
        return delegate.encode(normalize(rawPassword));
    }

    @Override
    public boolean matches(CharSequence rawPassword, String encodedPassword) {
        // bcrypt ignores everything after its limit, so a longer input could match a shorter password
        return delegate.matches(normalize(rawPassword), encodedPassword) && byteLength(rawPassword) <= PASSWORD_MAX_BYTES;
    }
}
