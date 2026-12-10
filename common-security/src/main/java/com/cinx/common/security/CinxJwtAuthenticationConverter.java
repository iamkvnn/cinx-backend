package com.cinx.common.security;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Converts Cinx access tokens into authorities.
 *
 * <p>The principal is the token's {@code sub}. The {@code roles} claim becomes {@code ROLE_*},
 * {@code entitlements} become {@code PERM_*}, and OAuth scopes remain {@code SCOPE_*}.</p>
 */
public class CinxJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {
    private static final Set<String> DEFAULT_CINX_ROLES = Set.of(
            "LEARNER", "INSTRUCTOR", "INSTRUCTOR_OPERATIONS", "CONTENT_REVIEWER",
            "CATALOG_MANAGER", "COMMUNITY_MODERATOR", "POLICY_MANAGER",
            "PROMOTION_MANAGER", "SUPPORT_AGENT", "IDENTITY_ADMIN",
            "FINANCE_OPERATOR", "REPORT_ANALYST", "NOTIFICATION_OPERATOR",
            "AI_OPERATOR", "PLATFORM_ADMIN", "BREAK_GLASS_ADMIN");
    private static final Pattern PERMISSION = Pattern.compile(
            "^[a-z][a-z0-9]*(?:[.-][a-z0-9]+)+$");

    private final Set<String> knownRoles;

    public CinxJwtAuthenticationConverter() {
        this(DEFAULT_CINX_ROLES);
    }

    /** An empty role set maps no human roles, as an internal (service-token) chain wants. */
    public CinxJwtAuthenticationConverter(Set<String> knownRoles) {
        this.knownRoles = Set.copyOf(knownRoles);
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        Set<GrantedAuthority> authorities = new LinkedHashSet<>();
        addRoles(jwt, authorities);
        addEntitlements(jwt, authorities);
        addScopes(jwt, authorities);

        return new JwtAuthenticationToken(jwt, authorities, jwt.getSubject());
    }

    private void addRoles(Jwt jwt, Set<GrantedAuthority> authorities) {
        Object roles = jwt.getClaims().get("roles");
        if (roles instanceof Collection<?> values) {
            values.forEach(value -> addRole(String.valueOf(value), authorities));
        }
    }

    private void addScopes(Jwt jwt, Set<GrantedAuthority> authorities) {
        String scope = jwt.getClaimAsString("scope");
        if (scope == null || scope.isBlank()) {
            return;
        }
        for (String value : scope.split(" ")) {
            if (!value.isBlank()) {
                authorities.add(new SimpleGrantedAuthority("SCOPE_" + value));
            }
        }
    }

    private void addEntitlements(Jwt jwt, Set<GrantedAuthority> authorities) {
        Object entitlements = jwt.getClaims().get("entitlements");
        if (entitlements instanceof Collection<?> values) {
            values.forEach(value -> addPermission(value, authorities));
        }
    }

    private void addPermission(Object value, Set<GrantedAuthority> authorities) {
        if (!(value instanceof String permission)) {
            return;
        }
        String normalized = permission.trim();
        if (PERMISSION.matcher(normalized).matches()) {
            authorities.add(new SimpleGrantedAuthority("PERM_" + normalized));
        }
    }

    private void addRole(String role, Set<GrantedAuthority> authorities) {
        if (role == null || role.isBlank()) {
            return;
        }
        String normalized = role.startsWith("ROLE_") ? role.substring(5) : role;
        if (knownRoles.contains(normalized)) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + normalized));
        }
    }
}
