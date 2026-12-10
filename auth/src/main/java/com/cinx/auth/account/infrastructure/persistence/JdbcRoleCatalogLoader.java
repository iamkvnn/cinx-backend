package com.cinx.auth.account.infrastructure.persistence;

import com.cinx.auth.account.application.port.RoleCatalogLoader;
import com.cinx.auth.account.domain.RoleCatalog;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

@Component
@RequiredArgsConstructor
class JdbcRoleCatalogLoader implements RoleCatalogLoader {
    private final JdbcTemplate jdbc;

    @Override
    public RoleCatalog load() {
        Map<String, Set<String>> children = new HashMap<>();
        jdbc.query("select parent_role, child_role from role_composite", rs -> {
            children.computeIfAbsent(rs.getString(1), key -> new HashSet<>()).add(rs.getString(2));
        });
        Map<String, Set<String>> permissions = new HashMap<>();
        jdbc.query("select role_code, permission from role_permission", rs -> {
            permissions.computeIfAbsent(rs.getString(1), key -> new HashSet<>()).add(rs.getString(2));
        });
        return new RoleCatalog(children, permissions);
    }
}
