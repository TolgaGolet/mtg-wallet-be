package com.mtg.mtgwalletbe.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.mtg.mtgwalletbe.entity.auditing.Auditable;
import com.mtg.mtgwalletbe.enums.Currency;
import com.mtg.mtgwalletbe.enums.converter.LenientCurrencyConverter;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

@Getter
@Setter
@ToString
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity // username and email need no extra @Index: their unique constraints already create one
// Intent-based changes (currency, password, profile) write only their own columns, so concurrent ones don't undo each other
@DynamicUpdate
public class WalletUser extends Auditable implements UserDetails {
    public static final int USERNAME_MIN_LENGTH = 3;
    public static final int USERNAME_MAX_LENGTH = 15;
    public static final String USERNAME_REGULAR_EXPRESSION = "^[a-zA-Z0-9]+$";
    public static final int EMAIL_MIN_LENGTH = 3;
    public static final int EMAIL_MAX_LENGTH = 100;
    public static final String EMAIL_REGULAR_EXPRESSION = "^[a-zA-Z0-9_!#$%&'*+/=?`{|}~^.-]+@[a-zA-Z0-9.-]+$";
    public static final int NAME_MIN_LENGTH = 3;
    public static final int NAME_MAX_LENGTH = 15;
    public static final int SURNAME_MAX_LENGTH = 15;
    public static final String PASSWORD_REGULAR_EXPRESSION = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[\\p{P}\\p{S}])[\\p{L}\\p{M}\\p{N}\\p{P}\\p{S} ]{8,64}$";
    public static final int PASSWORD_MAX_BYTES = 72; // bcrypt's limit; checked on new passwords (PasswordByteLimit)

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    @Column(unique = true, updatable = false)
    private Long id;
    @NotNull
    @Size(min = USERNAME_MIN_LENGTH, max = USERNAME_MAX_LENGTH)
    @Column(unique = true, length = USERNAME_MAX_LENGTH)
    private String username;
    @NotNull
    @Size(min = EMAIL_MIN_LENGTH, max = EMAIL_MAX_LENGTH)
    @Column(unique = true, length = EMAIL_MAX_LENGTH)
    private String email;
    @NotNull
    @Size(min = NAME_MIN_LENGTH, max = NAME_MAX_LENGTH)
    @Column(length = NAME_MAX_LENGTH)
    private String name;
    @Size(max = SURNAME_MAX_LENGTH)
    @Column(length = SURNAME_MAX_LENGTH)
    private String surname;
    @NotNull
    @ToString.Exclude // never in logs
    private String password;
    @ManyToMany(fetch = FetchType.EAGER)
    @ToString.Exclude
    @Builder.Default // without it, WalletUser.builder() leaves roles null
    private Set<Role> roles = new HashSet<>();
    // No collections of the user's accounts, payees, ...: a cascade makes CredentialGuard's refresh load all of them
    // LAZY: never read in a request, so the JWT filter's per-request user load doesn't join these
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "default_payee_id_for_expense")
    @JsonIgnore
    @ToString.Exclude
    private Payee defaultPayeeForExpense;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "default_payee_id_for_income")
    @JsonIgnore
    @ToString.Exclude
    private Payee defaultPayeeForIncome;
    @NotNull
    private Boolean isDefaultsCreated;
    @NotNull
    private Boolean isEmailVerified;
    @NotNull
    @Builder.Default
    private Boolean totpEnabled = false;
    @ToString.Exclude // never in logs
    private String totpSecret;
    @ToString.Exclude // never in logs; becomes totpSecret once a code proves the authenticator has it
    private String pendingTotpSecret;
    private LocalDateTime twoFactorRemovalAt; // account recovery: 2FA goes off at the first login after this
    @Column(length = EMAIL_MAX_LENGTH)
    private String pendingEmail; // becomes email once its verification link is opened
    // Brute-force protection (CredentialGuard). Logging in and confirming the password while logged in are counted
    // apart: anyone can fail a login, and that must not block a signed-in owner
    @Embedded
    @AttributeOverride(name = "failures", column = @Column(name = "password_failures"))
    @AttributeOverride(name = "failuresSince", column = @Column(name = "password_failures_since"))
    @AttributeOverride(name = "lockedUntil", column = @Column(name = "password_locked_until"))
    private AttemptCounter loginAttempts;
    @Embedded
    @AttributeOverride(name = "failures", column = @Column(name = "reauth_failures"))
    @AttributeOverride(name = "failuresSince", column = @Column(name = "reauth_failures_since"))
    @AttributeOverride(name = "lockedUntil", column = @Column(name = "reauth_locked_until"))
    private AttemptCounter reauthAttempts;
    @Embedded
    @AttributeOverride(name = "failures", column = @Column(name = "totp_failures"))
    @AttributeOverride(name = "failuresSince", column = @Column(name = "totp_failures_since"))
    @AttributeOverride(name = "lockedUntil", column = @Column(name = "totp_locked_until"))
    private AttemptCounter totpAttempts; // at login; knowing the password is enough to lock it, so the others are apart
    @Embedded
    @AttributeOverride(name = "failures", column = @Column(name = "reset_totp_failures"))
    @AttributeOverride(name = "failuresSince", column = @Column(name = "reset_totp_failures_since"))
    @AttributeOverride(name = "lockedUntil", column = @Column(name = "reset_totp_locked_until"))
    private AttemptCounter resetTotpAttempts;
    @Embedded
    @AttributeOverride(name = "failures", column = @Column(name = "reauth_totp_failures"))
    @AttributeOverride(name = "failuresSince", column = @Column(name = "reauth_totp_failures_since"))
    @AttributeOverride(name = "lockedUntil", column = @Column(name = "reauth_totp_locked_until"))
    private AttemptCounter reauthTotpAttempts;
    // The daily transaction limit (WalletUserRepository.countTransaction)
    private LocalDateTime transactionWindowStart;
    private Integer transactionsInWindow;
    @Column(length = 10)
    @Convert(converter = LenientCurrencyConverter.class) // a stale value must not break the per-request user load
    private Currency homeCurrency; // null until the user picks one
    // Which client (tab) saved homeCurrency and its pick counter, so a late-committing older pick is ignored
    @Column(length = 36)
    private String homeCurrencyClientId;
    private Long homeCurrencySequence;

    public boolean hasVerifiedEmail() {
        return Boolean.TRUE.equals(isEmailVerified);
    }

    /** Every 2FA field, for TwoFactorService.disable and account deletion: no secret may be left behind. */
    public void clearTwoFactor() {
        totpEnabled = Boolean.FALSE;
        totpSecret = null;
        pendingTotpSecret = null;
        twoFactorRemovalAt = null;
    }

    public AttemptCounter getLoginAttempts() {
        if (loginAttempts == null) {
            loginAttempts = new AttemptCounter();
        }
        return loginAttempts;
    }

    public AttemptCounter getReauthAttempts() {
        if (reauthAttempts == null) {
            reauthAttempts = new AttemptCounter();
        }
        return reauthAttempts;
    }

    public AttemptCounter getTotpAttempts() {
        if (totpAttempts == null) {
            totpAttempts = new AttemptCounter();
        }
        return totpAttempts;
    }

    public AttemptCounter getResetTotpAttempts() {
        if (resetTotpAttempts == null) {
            resetTotpAttempts = new AttemptCounter();
        }
        return resetTotpAttempts;
    }

    public AttemptCounter getReauthTotpAttempts() {
        if (reauthTotpAttempts == null) {
            reauthTotpAttempts = new AttemptCounter();
        }
        return reauthTotpAttempts;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return this.roles;
    }

    @Override
    public String getPassword() {
        return this.password;
    }

    @Override
    public String getUsername() {
        return this.username;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        return true;
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }
}
