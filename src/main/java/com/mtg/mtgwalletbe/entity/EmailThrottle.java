package com.mtg.mtgwalletbe.entity;

import com.mtg.mtgwalletbe.entity.auditing.Auditable;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDateTime;

/** How often one kind of user-triggered email went to one user (MailThrottleService). */
@Entity
@Getter
@Setter
@ToString
@NoArgsConstructor
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "purpose"}))
public class EmailThrottle extends Auditable {
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    @Column(unique = true, updatable = false)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    @ToString.Exclude
    private WalletUser user;
    @Column(nullable = false, length = 40) // a plain string: an enum's CHECK would need a manual change per new value
    private String purpose;
    @Column(nullable = false)
    private LocalDateTime windowStart;
    @Column(nullable = false)
    private LocalDateTime lastSentAt;
    @Column(nullable = false)
    private int sentCount;
}
