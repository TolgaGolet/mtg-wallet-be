package com.mtg.mtgwalletbe.repository;

import com.mtg.mtgwalletbe.entity.EmailThrottle;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface EmailThrottleRepository extends JpaRepository<EmailThrottle, Long> {
    Optional<EmailThrottle> findByUserIdAndPurpose(Long userId, String purpose);
}
