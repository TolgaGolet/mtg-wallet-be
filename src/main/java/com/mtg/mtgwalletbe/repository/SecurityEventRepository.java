package com.mtg.mtgwalletbe.repository;

import com.mtg.mtgwalletbe.entity.SecurityEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;

public interface SecurityEventRepository extends JpaRepository<SecurityEvent, Long> {
    @Modifying
    @Query("delete from SecurityEvent s where s.createdDate < :cutoff")
    int deleteByCreatedDateBefore(@Param("cutoff") LocalDateTime cutoff);
}
