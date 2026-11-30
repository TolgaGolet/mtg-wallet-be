package com.mtg.mtgwalletbe.entity;

import com.mtg.mtgwalletbe.entity.auditing.Auditable;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * A browser the user has logged in from. Its token only selects this row's failure counters at login, so nobody else's
 * wrong guesses lock the owner out of it; it never replaces the password or the second factor.
 */
@Entity
@Getter
@Setter
@ToString
@NoArgsConstructor
@Table(indexes = @Index(columnList = "user_id"))
public class TrustedDevice extends Auditable {
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    @Column(unique = true, updatable = false)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    @ToString.Exclude
    private WalletUser user;
    @Column(nullable = false, unique = true, length = 64)
    @ToString.Exclude
    private String tokenHash;
    @Column(nullable = false)
    private LocalDateTime lastUsedAt;
    @Column(length = SecurityEvent.USER_AGENT_MAX_LENGTH)
    private String userAgent;
    @Embedded
    private AttemptCounter attempts; // password
    @Embedded
    @AttributeOverride(name = "failures", column = @Column(name = "second_factor_failures"))
    @AttributeOverride(name = "failuresSince", column = @Column(name = "second_factor_failures_since"))
    @AttributeOverride(name = "lockedUntil", column = @Column(name = "second_factor_locked_until"))
    private AttemptCounter secondFactorAttempts;

    public AttemptCounter getAttempts() {
        if (attempts == null) {
            attempts = new AttemptCounter();
        }
        return attempts;
    }

    public AttemptCounter getSecondFactorAttempts() {
        if (secondFactorAttempts == null) {
            secondFactorAttempts = new AttemptCounter();
        }
        return secondFactorAttempts;
    }
}
