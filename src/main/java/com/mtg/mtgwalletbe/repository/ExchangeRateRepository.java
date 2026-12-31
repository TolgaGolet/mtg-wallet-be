package com.mtg.mtgwalletbe.repository;

import com.mtg.mtgwalletbe.entity.ExchangeRate;
import com.mtg.mtgwalletbe.enums.Currency;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public interface ExchangeRateRepository extends JpaRepository<ExchangeRate, Long> {
    record SavedRate(Currency currency, BigDecimal perUsd, Instant publishedAt) {
    }

    /** Always the committed values: entities would come from the request's session, without another thread's refresh. */
    @Query("SELECT new com.mtg.mtgwalletbe.repository.ExchangeRateRepository$SavedRate(r.currency, r.perUsd, r.publishedAt) FROM ExchangeRate r")
    List<SavedRate> findSavedRates();
}
