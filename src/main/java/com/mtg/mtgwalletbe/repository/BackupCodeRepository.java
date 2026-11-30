package com.mtg.mtgwalletbe.repository;

import com.mtg.mtgwalletbe.entity.BackupCode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BackupCodeRepository extends JpaRepository<BackupCode, Long> {
    /** @return 1 when the code existed and is now used up, otherwise 0 */
    @Modifying(flushAutomatically = true)
    @Query("delete from BackupCode b where b.user.id = :userId and b.codeHash = :hash")
    int deleteByUserIdAndHash(@Param("userId") Long userId, @Param("hash") String hash);

    @Modifying(flushAutomatically = true)
    @Query("delete from BackupCode b where b.user.id = :userId")
    int deleteAllOfUser(@Param("userId") Long userId);

    long countByUserId(Long userId);
}
