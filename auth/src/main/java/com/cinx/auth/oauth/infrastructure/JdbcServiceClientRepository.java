package com.cinx.auth.oauth.infrastructure;

import com.cinx.auth.oauth.domain.ServiceClient;
import com.cinx.auth.oauth.domain.ServiceClientRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Component
@RequiredArgsConstructor
class JdbcServiceClientRepository implements ServiceClientRepository {
    private final JdbcTemplate jdbc;

    @Override
    @Transactional(readOnly = true)
    public Optional<ServiceClient> find(String clientId) {
        // read on every token request: this client's three rows, not every client's
        List<ServiceClient> found = jdbc.query("select client_id, secret_hash, grant_types from service_client where client_id = ?",
                (rs, row) -> {
                    Map<String, Set<String>> permissions = new HashMap<>();
                    jdbc.query("select audience, permission from service_client_permission where client_id = ?", inner -> {
                        permissions.computeIfAbsent(inner.getString(1), key -> new HashSet<>()).add(inner.getString(2));
                    }, clientId);
                    Set<String> exchange = new HashSet<>();
                    jdbc.query("select audience from service_client_exchange_audience where client_id = ?", inner -> {
                        exchange.add(inner.getString(1));
                    }, clientId);
                    return new ServiceClient(rs.getString(1), rs.getString(2),
                            Set.copyOf(Arrays.asList(rs.getString(3).split(","))), permissions, exchange);
                }, clientId);
        return found.stream().findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ServiceClient> findAll() {
        Map<String, Map<String, Set<String>>> permissions = new HashMap<>();
        jdbc.query("select client_id, audience, permission from service_client_permission", rs -> {
            permissions.computeIfAbsent(rs.getString(1), key -> new HashMap<>())
                    .computeIfAbsent(rs.getString(2), key -> new HashSet<>()).add(rs.getString(3));
        });
        Map<String, Set<String>> exchange = new HashMap<>();
        jdbc.query("select client_id, audience from service_client_exchange_audience", rs -> {
            exchange.computeIfAbsent(rs.getString(1), key -> new HashSet<>()).add(rs.getString(2));
        });
        return jdbc.query("select client_id, secret_hash, grant_types from service_client", (rs, row) -> new ServiceClient(
                rs.getString(1), rs.getString(2), Set.copyOf(Arrays.asList(rs.getString(3).split(","))),
                permissions.getOrDefault(rs.getString(1), Map.of()), exchange.getOrDefault(rs.getString(1), Set.of())));
    }

    @Override
    @Transactional
    public void updateSecretHash(String clientId, String secretHash) {
        jdbc.update("update service_client set secret_hash = ? where client_id = ?", secretHash, clientId);
    }
}
