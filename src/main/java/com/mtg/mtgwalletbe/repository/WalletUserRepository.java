package com.mtg.mtgwalletbe.repository;

import com.mtg.mtgwalletbe.entity.WalletUser;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

public interface WalletUserRepository extends JpaRepository<WalletUser, Long> {
    Optional<WalletUser> findByUsername(String username);

    /** Row-locked read, for read-compare-write changes that concurrent requests must not interleave. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from WalletUser u where u.id = :id")
    Optional<WalletUser> findByIdForUpdate(@Param("id") Long id);

    Optional<WalletUser> findByEmail(String email);

    boolean existsByEmail(String email);

    boolean existsByIdAndEmail(Long id, String email);

    /**
     * Counts one created transaction, in a window that starts with the first one after the last window ended. One
     * statement, so parallel creates can't all pass; deleting transactions doesn't give anything back.
     *
     * @param cutoff windows that started before this are over
     * @return 0 when the user has already created max in the current window
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update WalletUser u
            set u.transactionsInWindow = case when u.transactionWindowStart > :cutoff then u.transactionsInWindow + 1 else 1 end,
                u.transactionWindowStart = case when u.transactionWindowStart > :cutoff then u.transactionWindowStart else :now end
            where u.id = :userId
              and (u.transactionWindowStart is null or u.transactionWindowStart <= :cutoff or u.transactionsInWindow < :max)
            """)
    int countTransaction(@Param("userId") Long userId, @Param("now") LocalDateTime now, @Param("cutoff") LocalDateTime cutoff, @Param("max") int max);
}
