package com.cinx.auth.account.application;

import com.cinx.auth.account.application.query.AccountView;

/** What a provider sign-in (Google) needs from accounts. */
public interface IExternalAccounts {
    /**
     * The account for this provider login: the linked one, else the one with the same email (linked now, and verified
     * if it was pending), else a new active learner without a password.
     */
    AccountView resolve(String provider, String subject, String email, String name);
}
