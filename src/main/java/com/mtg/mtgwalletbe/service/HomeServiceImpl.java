package com.mtg.mtgwalletbe.service;

import com.mtg.mtgwalletbe.annotation.Loggable;
import com.mtg.mtgwalletbe.api.response.CurrencyConversionResponse;
import com.mtg.mtgwalletbe.api.response.CurrencyConversionResponse.UsedRate;
import com.mtg.mtgwalletbe.api.response.GetNetValueResponse;
import com.mtg.mtgwalletbe.api.response.HomeScreenEnumResponse;
import com.mtg.mtgwalletbe.enums.Currency;
import com.mtg.mtgwalletbe.enums.Interval;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class HomeServiceImpl implements HomeService {
    private final AccountService accountService;
    private final TransactionService transactionService;
    private final UserService userService;
    private final ExchangeRateService exchangeRateService;

    @Override
    @Transactional(propagation = Propagation.SUPPORTS) // reads the principal only: no connection needed
    public HomeScreenEnumResponse getHomeScreenEnums() {
        return new HomeScreenEnumResponse(List.of(Currency.values()), userService.getHomeCurrency());
    }

    @Override
    @Loggable
    @Transactional
    public void updateHomeCurrency(String currencyValue, String clientId, Long sequence) {
        userService.setHomeCurrency(Currency.of(currencyValue), clientId, sequence);
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS) // getLatest may save new rates, which a read-only transaction would swallow
    public GetNetValueResponse getNetValue(String currencyValue, String intervalValue) {
        Currency currency = Currency.of(currencyValue);
        Interval interval = Interval.of(intervalValue);
        LocalDateTime now = LocalDateTime.now(); // one instant for both ends of the interval
        Map<Currency, BigDecimal> balances = accountService.getTotalBalancesByCurrentUser();
        Map<Currency, BigDecimal> profitLosses = transactionService.getProfitLossByCurrentUserAndDateInterval(getStartDateByInterval(now, interval), now);

        GetNetValueResponse response = new GetNetValueResponse();
        Set<Currency> toConvert = currenciesToConvert(currency, balances, profitLosses);
        ExchangeRates rates = toConvert.isEmpty() ? null : exchangeRateService.getLatest()
                .filter(latest -> latest.covers(toConvert) && latest.covers(Set.of(currency))).orElse(null);
        // Both with today's rates: the percentage compares them, and rate changes must not read as income or expense
        response.setNetValue(total(balances, currency, rates));
        response.setProfitLoss(total(profitLosses, currency, rates));
        response.setProfitLossPercentage(percentage(response.getNetValue(), response.getProfitLoss()));
        if (!toConvert.isEmpty()) {
            response.setConversion(conversion(currency, toConvert, rates));
        }
        return response;
    }

    /** The other currencies with an amount to add, in declared order. */
    private static Set<Currency> currenciesToConvert(Currency currency, Map<Currency, BigDecimal> balances, Map<Currency, BigDecimal> profitLosses) {
        Set<Currency> currencies = EnumSet.noneOf(Currency.class);
        Stream.of(balances, profitLosses).flatMap(amounts -> amounts.entrySet().stream())
                .filter(amount -> amount.getKey() != currency && amount.getValue().signum() != 0)
                .forEach(amount -> currencies.add(amount.getKey()));
        return currencies;
    }

    /** Without rates, only the picked currency's own amount: a sum of mixed currencies would mean nothing. */
    private static BigDecimal total(Map<Currency, BigDecimal> amounts, Currency currency, ExchangeRates rates) {
        BigDecimal total = rates == null ? amounts.getOrDefault(currency, BigDecimal.ZERO) : rates.convertAndSum(amounts, currency);
        return total.setScale(2, RoundingMode.HALF_UP);
    }

    private static CurrencyConversionResponse conversion(Currency currency, Set<Currency> converted, ExchangeRates rates) {
        if (rates == null) {
            return new CurrencyConversionResponse(false, false, null, List.of());
        }
        List<UsedRate> usedRates = converted.stream().map(other -> new UsedRate(other, rates.rate(other, currency))).toList();
        return new CurrencyConversionResponse(true, rates.outdated(), rates.publishedAt(), usedRates);
    }

    private static BigDecimal percentage(BigDecimal netValue, BigDecimal profitLoss) {
        if (profitLoss.signum() == 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal initialBalance = netValue.subtract(profitLoss);
        if (initialBalance.signum() <= 0) {
            return BigDecimal.valueOf(profitLoss.signum() * 100L);
        }
        return profitLoss.multiply(BigDecimal.valueOf(100)).divide(initialBalance, 2, RoundingMode.HALF_UP);
    }

    private static LocalDateTime getStartDateByInterval(LocalDateTime now, Interval interval) {
        LocalDateTime startDate = now;
        startDate = switch (interval) {
            case Interval.DAILY -> startDate.minusDays(1);
            case Interval.WEEKLY -> startDate.minusWeeks(1);
            case Interval.MONTHLY -> startDate.minusMonths(1);
            case Interval.YEARLY -> startDate.minusYears(1);
        };
        return startDate;
    }
}
