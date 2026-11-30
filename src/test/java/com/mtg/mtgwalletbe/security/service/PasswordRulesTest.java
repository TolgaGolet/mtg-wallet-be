package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.security.config.NfcPasswordEncoder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

// SEC-13: any printable character is allowed; length and composition rules are unchanged
class PasswordRulesTest {
    @ParameterizedTest
    @ValueSource(strings = {"Passw0rd!", "correct Horse 7-battery", "Abc12345_", "Abc12345~'/\\;[]=+", "AŞifre123-ğüı", "Abc1234$"})
    void allowed(String password) {
        assertThat(password).matches(WalletUser.PASSWORD_REGULAR_EXPRESSION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Ab1-", "abcdefg1-", "ABCDEFG1-", "Abcdefgh-", "Abcdefg12", "Abcdefg1 ", "Abc12345-\n", "Abc12345-\t"})
    void refused(String password) {
        assertThat(password).doesNotMatch(WalletUser.PASSWORD_REGULAR_EXPRESSION);
    }

    @Test
    void theSamePasswordTypedOnAnotherSystemMatches() {
        NfcPasswordEncoder encoder = new NfcPasswordEncoder();
        String hash = encoder.encode("Şifre123-"); // composed
        assertThat(encoder.matches("Şifre123-", hash)).isTrue(); // S + combining cedilla
    }

    @Test
    void existingHashesStayValid_andInputBeyondBcryptsLimitNeverMatches() {
        String old = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("Passw0rd!");
        assertThat(new NfcPasswordEncoder().matches("Passw0rd!", old)).isTrue();
        String longest = "a".repeat(WalletUser.PASSWORD_MAX_BYTES);
        NfcPasswordEncoder encoder = new NfcPasswordEncoder();
        assertThat(encoder.matches(longest + "x", encoder.encode(longest))).isFalse();
    }
}
