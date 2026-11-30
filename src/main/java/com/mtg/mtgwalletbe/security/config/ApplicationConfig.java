package com.mtg.mtgwalletbe.security.config;

import com.mtg.mtgwalletbe.exception.enums.GenericExceptionMessages;
import com.mtg.mtgwalletbe.repository.WalletUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
@RequiredArgsConstructor
public class ApplicationConfig {
    private final WalletUserRepository walletUserRepository;

    // No AuthenticationManager or AuthenticationProvider bean: passwords are checked only by CredentialGuard
    @Bean
    public UserDetailsService userDetailsService() {
        return username -> walletUserRepository.findByUsername(username)
                .orElseThrow(() -> new UsernameNotFoundException(GenericExceptionMessages.USER_NOT_FOUND.getMessage()));
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new NfcPasswordEncoder();
    }
}
