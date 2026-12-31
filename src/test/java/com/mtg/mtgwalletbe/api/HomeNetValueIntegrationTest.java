package com.mtg.mtgwalletbe.api;

import com.mtg.mtgwalletbe.entity.Account;
import com.mtg.mtgwalletbe.entity.UserToken;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.enums.AccountType;
import com.mtg.mtgwalletbe.enums.Currency;
import com.mtg.mtgwalletbe.enums.Status;
import com.mtg.mtgwalletbe.enums.TokenType;
import com.mtg.mtgwalletbe.repository.AccountRepository;
import com.mtg.mtgwalletbe.repository.ExchangeRateRepository;
import com.mtg.mtgwalletbe.repository.UserTokenRepository;
import com.mtg.mtgwalletbe.repository.WalletUserRepository;
import com.mtg.mtgwalletbe.security.service.JwtService;
import com.mtg.mtgwalletbe.service.ExchangeRateClient;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Home total through the real security chain, services and database (H2), with only the rate source faked. Not
 * @Transactional on purpose: the first request must save the rates it fetched, so later ones don't ask the source.
 */
@SpringBootTest
@ActiveProfiles("unittest")
class HomeNetValueIntegrationTest {
    @Autowired private WebApplicationContext context;
    @Autowired @Qualifier("springSecurityFilterChain") private Filter springSecurityFilterChain;
    @Autowired private WalletUserRepository userRepository;
    @Autowired private UserTokenRepository userTokenRepository;
    @Autowired private AccountRepository accountRepository;
    @Autowired private ExchangeRateRepository exchangeRateRepository;
    @Autowired private JwtService jwtService;
    @MockitoBean private ExchangeRateClient client;

    @Test
    void addsUpEveryCurrency_andSavesTheRatesItFetched() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(springSecurityFilterChain).build();
        WalletUser user = userRepository.save(WalletUser.builder().username("homer").email("homer@example.com").name("homer")
                .password("hash").isDefaultsCreated(true).isEmailVerified(true).build());
        String token = jwtService.generateToken(user);
        userTokenRepository.save(UserToken.builder().user(user).token(token).tokenType(TokenType.BEARER).expired(false).revoked(false).build());
        account(user, "Cash", "100", Currency.TRY);
        account(user, "Bank", "100", Currency.TRY);
        account(user, "Euros", "2", Currency.EUR);
        Instant publishedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        when(client.fetchLatest()).thenReturn(new ExchangeRateClient.PublishedRates(
                Map.of(Currency.USD, BigDecimal.ONE, Currency.TRY, new BigDecimal("40"), Currency.EUR, new BigDecimal("0.8")), publishedAt));
        when(client.isConfigured()).thenReturn(true); // last: the refresh at startup may still be running, and would use a half-set mock

        mvc.perform(get("/home/net-value").param("currencyValue", "TRY").param("intervalValue", "D").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.netValue").value(300.0))
                .andExpect(jsonPath("$.conversion.available").value(true))
                .andExpect(jsonPath("$.conversion.outdated").value(false))
                .andExpect(jsonPath("$.conversion.publishedAt").value(publishedAt.toString()))
                .andExpect(jsonPath("$.conversion.rates.length()").value(1))
                .andExpect(jsonPath("$.conversion.rates[0].currency.value").value("EUR"));
        mvc.perform(get("/home/net-value").param("currencyValue", "EUR").param("intervalValue", "D").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.netValue").value(6.0));

        assertThat(exchangeRateRepository.findAll()).hasSize(Currency.values().length);
        verify(client, times(1)).fetchLatest();
    }

    private void account(WalletUser user, String name, String balance, Currency currency) {
        accountRepository.save(Account.builder().user(user).name(name).type(AccountType.CASH)
                .balance(new BigDecimal(balance)).currency(currency).status(Status.ACTIVE).build());
    }
}
