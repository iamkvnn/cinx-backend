package com.cinx.auth.oauth.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.auth.oauth.domain.ServiceClient;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;

class JdbcServiceClientRowMappingTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);

    private static ResultSet row(String... columns) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        for (int i = 0; i < columns.length; i++) when(rs.getString(i + 1)).thenReturn(columns[i]);
        return rs;
    }

    @Test
    @SuppressWarnings("unchecked")
    void oneClientIsAssembledFromItsThreeTables() throws Exception {
        ResultSet client = row("c1", "hash", "client_credentials,token-exchange");
        ResultSet permission = row("cinx-user", "user:read");
        ResultSet audience = row("cinx-api");
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(1);
            handler.processRow(call.<String>getArgument(0).contains("permission") ? permission : audience);
            return null;
        }).when(jdbc).query(any(String.class), any(RowCallbackHandler.class), eq("c1"));
        doAnswer(call -> {
            RowMapper<Object> mapper = call.getArgument(1);
            return List.of(mapper.mapRow(client, 0));
        }).when(jdbc).query(contains("from service_client where"), any(RowMapper.class), eq("c1"));

        assertThat(new JdbcServiceClientRepository(jdbc).find("c1")).contains(new ServiceClient("c1", "hash",
                Set.of("client_credentials", "token-exchange"), Map.of("cinx-user", Set.of("user:read")),
                Set.of("cinx-api")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void allClientsGetTheirOwnPermissionsAndNoneByDefault() throws Exception {
        List<ResultSet> permissions = List.of(row("c1", "cinx-user", "user:read"), row("c1", "cinx-user", "user:write"));
        List<ResultSet> audiences = List.of(row("c1", "cinx-api"));
        List<ResultSet> clients = List.of(row("c1", "h1", "client_credentials"), row("c2", null, "token-exchange"));
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(1);
            for (ResultSet rs : call.<String>getArgument(0).contains("permission") ? permissions : audiences) {
                handler.processRow(rs);
            }
            return null;
        }).when(jdbc).query(any(String.class), any(RowCallbackHandler.class));
        doAnswer(call -> {
            RowMapper<Object> mapper = call.getArgument(1);
            List<Object> mapped = new ArrayList<>();
            for (ResultSet rs : clients) mapped.add(mapper.mapRow(rs, mapped.size()));
            return mapped;
        }).when(jdbc).query(any(String.class), any(RowMapper.class));

        assertThat(new JdbcServiceClientRepository(jdbc).findAll()).containsExactly(
                new ServiceClient("c1", "h1", Set.of("client_credentials"),
                        Map.of("cinx-user", Set.of("user:read", "user:write")), Set.of("cinx-api")),
                new ServiceClient("c2", null, Set.of("token-exchange"), Map.of(), Set.of()));
    }

    @Test
    void theSecretHashIsUpdatedForOneClient() {
        new JdbcServiceClientRepository(jdbc).updateSecretHash("c1", "new-hash");

        verify(jdbc).update(contains("set secret_hash"), eq("new-hash"), eq("c1"));
    }
}
