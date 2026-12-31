package com.mtg.mtgwalletbe.service;

import com.mtg.mtgwalletbe.api.response.CurrencyConversionResponse;
import com.mtg.mtgwalletbe.api.response.GetNetValueResponse;
import com.mtg.mtgwalletbe.api.response.HomeScreenEnumResponse;
import com.mtg.mtgwalletbe.enums.Currency;
import com.mtg.mtgwalletbe.exception.InvalidEnumValueException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// CQ-05: profit/loss percentage edge cases (patched by hand in e30f519)
@ExtendWith(MockitoExtension.class)
class HomeServiceImplTest {
    private static final Instant PUBLISHED_AT = Instant.parse("2026-11-10T09:00:00Z");

    @Mock private AccountService accountService;
    @Mock private TransactionService transactionService;
    @Mock private UserService userService;
    @Mock private ExchangeRateService exchangeRateService;
    @InjectMocks private HomeServiceImpl service;

    @Test
    void getHomeScreenEnums_returnsSavedCurrency_andCurrenciesInDeclaredOrder() {
        when(userService.getHomeCurrency()).thenReturn(Currency.TRY);

        HomeScreenEnumResponse response = service.getHomeScreenEnums();

        assertThat(response.getSelectedCurrency()).isEqualTo(Currency.TRY);
        assertThat(response.getCurrencies()).containsExactly(Currency.values());
    }

    @Test
    void getHomeScreenEnums_withoutSavedCurrency_returnsNullSelection() {
        assertThat(service.getHomeScreenEnums().getSelectedCurrency()).isNull();
    }

    @Test
    void updateHomeCurrency_savesTheResolvedCurrency() {
        service.updateHomeCurrency("TRY", "tab-1", 3L);

        verify(userService).setHomeCurrency(Currency.TRY, "tab-1", 3L);
    }

    @Test
    void updateHomeCurrency_unknownValue_isRejected() {
        assertThatThrownBy(() -> service.updateHomeCurrency("XXX", null, null)).isInstanceOf(InvalidEnumValueException.class);
        verifyNoInteractions(userService);
    }

    private void amounts(Map<Currency, BigDecimal> balances, Map<Currency, BigDecimal> profitLosses) {
        when(accountService.getTotalBalancesByCurrentUser()).thenReturn(balances);
        when(transactionService.getProfitLossByCurrentUserAndDateInterval(any(), any())).thenReturn(profitLosses);
    }

    // Round made-up rates: 1 USD = 40 TRY = 0.8 EUR, so 1 EUR = 50 TRY
    private void savedRates(boolean outdated) {
        when(exchangeRateService.getLatest()).thenReturn(Optional.of(new ExchangeRates(
                Map.of(Currency.USD, BigDecimal.ONE, Currency.TRY, new BigDecimal("40"), Currency.EUR, new BigDecimal("0.8")),
                PUBLISHED_AT, outdated)));
    }

    @ParameterizedTest(name = "net={0}, P/L={1} -> {2}%")
    @CsvSource({
            "1000, 0, 0",        // no activity
            "1100, 100, 10.00",  // initial 1000, +100
            "900, -100, -10.00", // initial 1000, -100
            "100, 100, 100",     // initial balance 0 -> capped at +100%
            "-50, 100, 100",     // initial balance negative -> sign only
            "-150, -100, -100"   // initial -50, loss -> -100%
    })
    void profitLossPercentage(String netValue, String profitLoss, String expectedPercentage) {
        amounts(Map.of(Currency.TRY, new BigDecimal(netValue)), Map.of(Currency.TRY, new BigDecimal(profitLoss)));

        GetNetValueResponse response = service.getNetValue("TRY", "M");

        assertThat(response.getNetValue()).isEqualByComparingTo(netValue);
        assertThat(response.getProfitLoss()).isEqualByComparingTo(profitLoss);
        assertThat(response.getProfitLossPercentage()).isEqualByComparingTo(expectedPercentage);
    }

    // The interval start is exactly one unit before the end, and both ends come from a single "now"
    @ParameterizedTest
    @CsvSource({"D, DAYS", "W, WEEKS", "M, MONTHS", "Y, YEARS"})
    void getNetValue_usesAStartDateOneIntervalBeforeNow(String interval, ChronoUnit unit) {
        amounts(Map.of(), Map.of());

        service.getNetValue("USD", interval);

        ArgumentCaptor<LocalDateTime> start = ArgumentCaptor.forClass(LocalDateTime.class);
        ArgumentCaptor<LocalDateTime> end = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(transactionService).getProfitLossByCurrentUserAndDateInterval(start.capture(), end.capture());
        assertThat(start.getValue()).isEqualTo(end.getValue().minus(1, unit));
    }

    // --- currency conversion ---

    @ParameterizedTest(name = "shown in {0}: net {1}, P/L {2}")
    @CsvSource({
            "TRY, 4500.00, 600.00", // 200 + 100*40 + 6*50; 200 + 10*40
            "USD, 112.50, 15.00",
            "EUR, 90.00, 12.00"
    })
    void mixedAccounts_areAllConvertedIntoThePickedCurrency(String currency, String netValue, String profitLoss) {
        savedRates(false);
        amounts(Map.of(Currency.TRY, new BigDecimal("200"), Currency.USD, new BigDecimal("100"), Currency.EUR, new BigDecimal("6")),
                Map.of(Currency.TRY, new BigDecimal("200"), Currency.USD, new BigDecimal("10")));

        GetNetValueResponse response = service.getNetValue(currency, "M");

        assertThat(response.getNetValue()).isEqualTo(new BigDecimal(netValue));
        assertThat(response.getProfitLoss()).isEqualTo(new BigDecimal(profitLoss));
        assertThat(response.getProfitLossPercentage()).isEqualByComparingTo("15.38"); // the same in every currency
    }

    @Test
    void conversion_listsOnlyTheRatesUsed_perUnitOfTheOtherCurrency() {
        savedRates(false);
        amounts(Map.of(Currency.TRY, BigDecimal.TEN, Currency.EUR, BigDecimal.ONE, Currency.USD, BigDecimal.ZERO), Map.of());

        CurrencyConversionResponse conversion = service.getNetValue("TRY", "M").getConversion();

        assertThat(conversion.isAvailable()).isTrue();
        assertThat(conversion.isOutdated()).isFalse();
        assertThat(conversion.getPublishedAt()).isEqualTo(PUBLISHED_AT);
        assertThat(conversion.getRates()).singleElement().satisfies(used -> {
            assertThat(used.getCurrency()).isEqualTo(Currency.EUR);
            assertThat(used.getRate()).isEqualByComparingTo("50");
        });
    }

    @Test
    void conversion_isMarkedOutdated_butStillConverts() {
        savedRates(true);
        amounts(Map.of(Currency.USD, BigDecimal.ONE), Map.of());

        GetNetValueResponse response = service.getNetValue("TRY", "M");

        assertThat(response.getConversion().isOutdated()).isTrue();
        assertThat(response.getNetValue()).isEqualByComparingTo("40");
    }

    @Test
    void negativeBalances_reduceTheTotal() {
        savedRates(false);
        amounts(Map.of(Currency.TRY, new BigDecimal("1000"), Currency.EUR, new BigDecimal("-30")), Map.of());

        assertThat(service.getNetValue("TRY", "M").getNetValue()).isEqualByComparingTo("-500");
    }

    // 0.004 + 0.004 USD: rounding each part first would lose both
    @Test
    void totals_areRoundedOnce_atTheEnd() {
        savedRates(false);
        amounts(Map.of(Currency.TRY, new BigDecimal("0.16"), Currency.EUR, new BigDecimal("0.0032")), Map.of());

        assertThat(service.getNetValue("USD", "M").getNetValue()).isEqualTo(new BigDecimal("0.01"));
    }

    @Test
    void withoutUsableRates_onlyThePickedCurrencyCounts_andConversionIsUnavailable() {
        when(exchangeRateService.getLatest()).thenReturn(Optional.empty());
        amounts(Map.of(Currency.TRY, new BigDecimal("200"), Currency.USD, new BigDecimal("100")), Map.of(Currency.USD, BigDecimal.TEN));

        GetNetValueResponse response = service.getNetValue("TRY", "M");

        assertThat(response.getNetValue()).isEqualByComparingTo("200");
        assertThat(response.getProfitLoss()).isEqualByComparingTo("0");
        assertThat(response.getConversion().isAvailable()).isFalse();
        assertThat(response.getConversion().getRates()).isEmpty();
    }

    @Test
    void aMissingRate_makesConversionUnavailable() {
        when(exchangeRateService.getLatest()).thenReturn(Optional.of(new ExchangeRates(
                Map.of(Currency.USD, BigDecimal.ONE, Currency.TRY, new BigDecimal("40")), PUBLISHED_AT, false)));
        amounts(Map.of(Currency.TRY, BigDecimal.TEN, Currency.EUR, BigDecimal.ONE), Map.of());

        assertThat(service.getNetValue("TRY", "M").getConversion().isAvailable()).isFalse();
    }

    @Test
    void anEmptyAccountInACurrencyWithoutARate_doesNotBreakTheTotal() {
        when(exchangeRateService.getLatest()).thenReturn(Optional.of(new ExchangeRates(
                Map.of(Currency.USD, BigDecimal.ONE, Currency.TRY, new BigDecimal("40")), PUBLISHED_AT, false)));
        amounts(Map.of(Currency.USD, BigDecimal.TEN, Currency.EUR, new BigDecimal("0.00")), Map.of());

        assertThat(service.getNetValue("TRY", "M").getNetValue()).isEqualByComparingTo("400");
    }

    @Test
    void onlyThePickedCurrency_needsNoRates_andReportsNoConversion() {
        amounts(Map.of(Currency.TRY, new BigDecimal("200"), Currency.USD, new BigDecimal("0.00")), Map.of(Currency.TRY, BigDecimal.ONE));

        assertThat(service.getNetValue("TRY", "M").getConversion()).isNull();
        verifyNoInteractions(exchangeRateService);
    }

    @Test
    void withoutAccounts_everythingIsZero() {
        amounts(Map.of(), Map.of());

        GetNetValueResponse response = service.getNetValue("TRY", "M");

        assertThat(response.getNetValue()).isEqualByComparingTo("0");
        assertThat(response.getProfitLossPercentage()).isEqualByComparingTo("0");
        assertThat(response.getConversion()).isNull();
    }
}
