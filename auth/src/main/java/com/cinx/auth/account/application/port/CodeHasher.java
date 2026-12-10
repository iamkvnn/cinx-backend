package com.cinx.auth.account.application.port;

import com.cinx.auth.account.domain.EmailCodePurpose;

/** Port: keyed hash of an email code, so a leaked table cannot be brute-forced offline. */
public interface CodeHasher {
    String hash(String accountId, EmailCodePurpose purpose, String code);
}
