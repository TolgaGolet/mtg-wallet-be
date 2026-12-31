package com.mtg.mtgwalletbe.api.response;

import com.mtg.mtgwalletbe.enums.Currency;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** How the amounts of other currencies got into a total. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CurrencyConversionResponse {
    private boolean available; // false: a needed rate was never saved, so the total holds only the picked currency
    private boolean outdated; // the rates are older than mtgWallet.exchangeRate.maxAge
    private Instant publishedAt; // null when not available
    private List<UsedRate> rates; // only the currencies that were converted, in declared order

    /** One unit of {@code currency} is worth {@code rate} in the picked currency. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UsedRate {
        private Currency currency;
        private BigDecimal rate;
    }
}
