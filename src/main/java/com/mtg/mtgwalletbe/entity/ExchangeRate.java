package com.mtg.mtgwalletbe.entity;

import com.mtg.mtgwalletbe.entity.auditing.Auditable;
import com.mtg.mtgwalletbe.enums.Currency;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.Instant;

/** The latest known rate of one currency (one row per currency, no history). Written only by ExchangeRateService. */
@Entity
@Getter
@Setter
@ToString
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExchangeRate extends Auditable {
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
