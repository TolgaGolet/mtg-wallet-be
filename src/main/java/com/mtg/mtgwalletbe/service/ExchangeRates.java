package com.mtg.mtgwalletbe.service;

import com.mtg.mtgwalletbe.enums.Currency;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;

/**
 * One consistent set of rates.
 *
 * @param perUsd      how much of each currency one US dollar buys
 * @param publishedAt the source's own time for the rates
 * @param outdated    whether the rates are older than mtgWallet.exchangeRate.maxAge
 */
public record ExchangeRates(Map<Currency, BigDecimal> perUsd, Instant publishedAt, boolean outdated) {

    public boolean covers(Collection<Currency> currencies) {
        return perUsd.keySet().containsAll(currencies);
    }

    /** How much of {@code to} one unit of {@code from} buys. */
    public BigDecimal rate(Currency from, Currency to) {
        return perUsd.get(to).divide(perUsd.get(from), MathContext.DECIMAL64);
    }

    /** The total in {@code to}. Not rounded, so callers round once, at the end. A zero amount needs no rate. */
    public BigDecimal convertAndSum(Map<Currency, BigDecimal> amounts, Currency to) {
        return amounts.entrySet().stream()
                .filter(amount -> amount.getValue().signum() != 0)
                .map(amount -> amount.getKey() == to
                        ? amount.getValue()
                        : amount.getValue().multiply(perUsd.get(to)).divide(perUsd.get(amount.getKey()), MathContext.DECIMAL128))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
