package com.cinx.auth.mfa.domain;

import java.util.Optional;

public interface TotpCredentialRepository {
    /** The account's credential, write-locked until the transaction ends. */
    Optional<TotpCredential> lock(String accountId);

    /** Stores the credential, replacing an earlier unconfirmed one. */
    TotpCredential save(TotpCredential credential);

    void delete(String accountId);
}
