package com.cinx.auth.account.application.port;

/** Port: second-factor and linked-login facts about an account, read from the tables other features own. */
public interface AccountSecurityLookup {
    Facts facts(String accountId);

    record Facts(boolean googleLinked, boolean totpConfirmed, int recoveryCodesLeft) {
    }
}
