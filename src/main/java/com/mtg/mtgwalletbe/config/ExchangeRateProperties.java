package com.mtg.mtgwalletbe.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Binds mtgWallet.exchangeRate.* (application.properties).
 *
 * @param appId  the Open Exchange Rates App ID (OPEN_EXCHANGE_RATES_APP_ID env var). Blank: rates are never fetched
 * @param maxAge how old rates may get before the user is warned (EXCHANGE_RATE_MAX_AGE env var), not counting the
 *               hours the currency market is closed
 */
@ConfigurationProperties(prefix = "mtg-wallet.exchange-rate")
public record ExchangeRateProperties(@DefaultValue("") String appId, @DefaultValue("3h") Duration maxAge) {
    @Override
    public String toString() {
        return "ExchangeRateProperties[maxAge=" + maxAge + "]"; // never the App ID
    }
}
