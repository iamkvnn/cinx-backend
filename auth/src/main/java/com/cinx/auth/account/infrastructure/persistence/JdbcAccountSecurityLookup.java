package com.cinx.auth.account.infrastructure.persistence;

import com.cinx.auth.account.application.port.AccountSecurityLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
class JdbcAccountSecurityLookup implements AccountSecurityLookup {
    private final JdbcTemplate jdbc;

    @Override
    @Transactional(readOnly = true)
    public Facts facts(String accountId) {
        boolean google = count("select count(*) from external_identity where account_id = ? and provider = 'google'", accountId) > 0;
        boolean totp = count("select count(*) from totp_credential where account_id = ? and confirmed_at is not null", accountId) > 0;
        int recovery = totp ? count("select count(*) from recovery_code where account_id = ? and used_at is null", accountId) : 0;
        return new Facts(google, totp, recovery);
    }

    private int count(String sql, String accountId) {
        Integer value = jdbc.queryForObject(sql, Integer.class, accountId);
        return value == null ? 0 : value;
    }
}
