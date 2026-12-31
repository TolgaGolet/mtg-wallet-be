package com.mtg.mtgwalletbe.entity;

import com.mtg.mtgwalletbe.enums.Currency;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The latest known rate of one currency (one row per currency, no history). Written only by ExchangeRateService. Not
 * Auditable: it belongs to no user, and a refresh started by a request would store that user's name on it.
 */
@Entity
@Getter
@Setter
@ToString
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExchangeRate {
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    @Column(unique = true, updatable = false)
    private Long id;
    @Column(nullable = false, unique = true, length = 10)
    private Currency currency;
    @Column(nullable = false, precision = 20, scale = 10)
    private BigDecimal perUsd; // how much of the currency one US dollar buys
    @Column(nullable = false)
    private Instant publishedAt; // the source's own time for the rate
    @Column(nullable = false)
    private Instant fetchedAt;
}
