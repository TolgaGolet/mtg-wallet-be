package com.mtg.mtgwalletbe.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import lombok.Getter;
import lombok.Setter;

@Entity
@Getter
@Setter
public class EmailVerificationToken extends OneTimeToken {
    /** The address the link was mailed to: only that one may become verified. Null on rows older than the column. */
    @Column(length = WalletUser.EMAIL_MAX_LENGTH)
    private String email;
}
