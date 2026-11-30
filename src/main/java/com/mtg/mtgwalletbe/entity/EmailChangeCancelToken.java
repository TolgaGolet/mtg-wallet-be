package com.mtg.mtgwalletbe.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * Lets the owner of the old address undo an email change, also after it was applied. While it is live, the old
 * address counts as taken (EmailAvailability), so nobody can register it and block the undo.
 */
@Entity
@Getter
@Setter
@Table(indexes = @Index(columnList = "previousEmail"))
public class EmailChangeCancelToken extends OneTimeToken {
    @Column(length = WalletUser.EMAIL_MAX_LENGTH, nullable = false)
    private String previousEmail;
}
