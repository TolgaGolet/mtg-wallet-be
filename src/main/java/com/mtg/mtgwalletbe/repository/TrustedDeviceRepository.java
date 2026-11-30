package com.mtg.mtgwalletbe.repository;

import com.mtg.mtgwalletbe.entity.TrustedDevice;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TrustedDeviceRepository extends JpaRepository<TrustedDevice, Long> {
    Optional<TrustedDevice> findByUserIdAndTokenHash(Long userId, String tokenHash);

    Optional<TrustedDevice> findByIdAndUserId(Long id, Long userId);

    List<TrustedDevice> findAllByUserIdOrderByLastUsedAtDescIdDesc(Long userId);
}
