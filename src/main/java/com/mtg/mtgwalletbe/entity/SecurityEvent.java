package com.mtg.mtgwalletbe.entity;

import com.mtg.mtgwalletbe.entity.auditing.Auditable;
import jakarta.persistence.*;
import lombok.*;

/** Security audit trail (SecurityAuditService). Never holds passwords, tokens, codes or emails. */
@Entity
@Getter
@Setter
@ToString
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table(indexes = {
        @Index(columnList = "createdDate"), // retention cleanup
        @Index(columnList = "userId, createdDate")
})
public class SecurityEvent extends Auditable {
    public static final int IP_MAX_LENGTH = 45;
    public static final int USER_AGENT_MAX_LENGTH = 255;

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    @Column(unique = true, updatable = false)
    private Long id;
    @Column(nullable = false, length = 40) // plain strings: an enum's CHECK would need a manual change per new value
    private String event;
    @Column(nullable = false, length = 10)
    private String outcome;
    private Long userId; // null when no account matched; not a foreign key, so the trail outlives the account
    @Column(length = IP_MAX_LENGTH)
    private String ip;
    @Column(length = USER_AGENT_MAX_LENGTH)
    private String userAgent;
}
