package com.mtg.mtgwalletbe.entity;

import jakarta.persistence.Entity;

/** Cancels a scheduled two-factor removal. */
@Entity
public class AccountRecoveryCancelToken extends OneTimeToken {
}
