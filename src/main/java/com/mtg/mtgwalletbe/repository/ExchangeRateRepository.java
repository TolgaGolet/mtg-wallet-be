package com.mtg.mtgwalletbe.repository;

import com.mtg.mtgwalletbe.entity.ExchangeRate;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ExchangeRateRepository extends JpaRepository<ExchangeRate, Long> {
}
