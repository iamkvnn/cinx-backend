package com.cinx.auth.account.application;

import com.cinx.auth.account.application.query.AccountView;

import java.util.Optional;

/** What other features may ask of accounts. */
public interface IAccountDirectory {
    Optional<AccountView> find(String accountId);
}
