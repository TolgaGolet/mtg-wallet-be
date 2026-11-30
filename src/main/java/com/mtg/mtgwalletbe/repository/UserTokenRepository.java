package com.mtg.mtgwalletbe.repository;

import org.springframework.data.repository.query.Param;
import com.mtg.mtgwalletbe.entity.UserToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface UserTokenRepository extends JpaRepository<UserToken, Long> {
    @Query("select ut from UserToken ut where ut.user.id = :id and (ut.expired = false or ut.revoked = false)")
    // Tokens not yet both expired and revoked, i.e. the ones a "revoke all" still has to mark
    List<UserToken> findAllNotFullyRevokedTokensByUserId(Long id);

    /** Uses a token up. @return 0 when it was used or revoked meanwhile, so only one of two parallel uses succeeds */
    @Modifying(flushAutomatically = true)
    @Query("delete from UserToken t where t.id = :id and t.revoked = false and t.expired = false")
    int consume(@Param("id") Long id);

    @Modifying(flushAutomatically = true)
    @Query("delete from UserToken t where t.user.id = :userId and t.device.id = :deviceId")
    void deleteByDevice(@Param("userId") Long userId, @Param("deviceId") Long deviceId);

    @Modifying(flushAutomatically = true)
    @Query("delete from UserToken t where t.user.id = :userId and t.device is null")
    void deleteWithoutDevice(@Param("userId") Long userId);

    @Modifying(flushAutomatically = true)
    @Query("delete from UserToken t where t.user.id = :userId and (t.revoked = true or t.expired = true)")
    void deleteInactive(@Param("userId") Long userId);

    Optional<UserToken> findByToken(String token);
}
