package com.cinx.auth.account.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.auth.account.application.port.AccountSecurityLookup.Facts;
import com.cinx.auth.account.domain.RoleCatalog;
import java.sql.ResultSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

class AccountJdbcReadersTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);

    private void count(String table, Integer value) {
        when(jdbc.queryForObject(contains(table), eq(Integer.class), eq("a1"))).thenReturn(value);
    }

    @Test
    void securityFactsCountLinkedGoogleConfirmedTotpAndUnusedRecoveryCodes() {
        count("external_identity", 1);
        count("totp_credential", 1);
        count("recovery_code", 7);

        assertThat(new JdbcAccountSecurityLookup(jdbc).facts("a1")).isEqualTo(new Facts(true, true, 7));
    }

    @Test
    void withoutTotpRecoveryCodesAreNotCounted() {
        count("external_identity", null);
        count("totp_credential", 0);

        assertThat(new JdbcAccountSecurityLookup(jdbc).facts("a1")).isEqualTo(new Facts(false, false, 0));
        verify(jdbc, never()).queryForObject(contains("recovery_code"), eq(Integer.class), eq("a1"));
    }

    private void rows(String table, List<String[]> rows) {
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(1);
            for (String[] row : rows) {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getString(1)).thenReturn(row[0]);
                when(rs.getString(2)).thenReturn(row[1]);
                handler.processRow(rs);
            }
            return null;
        }).when(jdbc).query(contains(table), any(RowCallbackHandler.class));
    }

    @Test
    void theRoleCatalogFollowsCompositesAndCollectsTheirPermissions() {
        rows("role_composite", List.of(new String[]{"ADMIN", "OPERATOR"}, new String[]{"ADMIN", "SUPPORT"}));
        rows("role_permission", List.of(new String[]{"OPERATOR", "course:write"}, new String[]{"SUPPORT", "user:read"}));

        RoleCatalog catalog = new JdbcRoleCatalogLoader(jdbc).load();

        assertThat(catalog.effectiveRoles(List.of("ADMIN"))).containsExactly("ADMIN", "OPERATOR", "SUPPORT");
        assertThat(catalog.entitlements(List.of("ADMIN"))).containsExactly("course:write", "user:read");
    }
}
