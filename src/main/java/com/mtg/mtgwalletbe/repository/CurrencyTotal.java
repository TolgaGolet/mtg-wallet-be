package com.mtg.mtgwalletbe.repository;

import com.mtg.mtgwalletbe.enums.Currency;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** One row of a "SUM ... GROUP BY currency" query. */
public record CurrencyTotal(Currency currency, BigDecimal total) {
    public static Map<Currency, BigDecimal> toMap(List<CurrencyTotal> totals) {
        Map<Currency, BigDecimal> map = new EnumMap<>(Currency.class);
        totals.forEach(row -> map.put(row.currency(), row.total()));
        return map;
    }
}
