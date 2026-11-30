package com.mtg.mtgwalletbe.exception;

import com.mtg.mtgwalletbe.exception.enums.GenericExceptionMessages;

/**
 * A wrong password or second factor (CredentialGuard). The one business error that must NOT roll back: the failure
 * counter written just before it has to commit. Every transactional service it passes through therefore declares
 * {@code @Transactional(noRollbackFor = CredentialsRejectedException.class)} and checks credentials before any other
 * write.
 */
public class CredentialsRejectedException extends MtgWalletGenericException {
    public CredentialsRejectedException(GenericExceptionMessages error) {
        super(error);
    }
}
