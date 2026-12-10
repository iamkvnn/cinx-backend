package com.cinx.auth.account.domain;

import java.util.Optional;

public interface EmailCodeRepository {
    /** The account's code for a purpose, write-locked until the transaction ends. */
    Optional<EmailCode> lock(String accountId, EmailCodePurpose purpose);

    EmailCode save(EmailCode code);
}
