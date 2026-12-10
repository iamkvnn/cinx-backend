package com.cinx.auth.account.domain;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** The role rules: which roles a composite role includes, and the permissions each role carries. */
public class RoleCatalog {
    private final Map<String, Set<String>> children;
    private final Map<String, Set<String>> permissions;

    public RoleCatalog(Map<String, Set<String>> children, Map<String, Set<String>> permissions) {
        this.children = Map.copyOf(children);
        this.permissions = Map.copyOf(permissions);
    }

    /** The held roles plus every role they include, deeply (PLATFORM_ADMIN includes the operator roles). */
    public Set<String> effectiveRoles(Collection<String> held) {
        Set<String> result = new TreeSet<>();
        held.forEach(role -> collect(role, result));
        return result;
    }

    /** Permissions of the effective roles, sorted. */
    public Set<String> entitlements(Collection<String> held) {
        Set<String> result = new TreeSet<>();
        effectiveRoles(held).forEach(role -> result.addAll(permissions.getOrDefault(role, Set.of())));
        return result;
    }

    private void collect(String role, Set<String> result) {
        if (!result.add(role)) return;
        children.getOrDefault(role, Set.of()).forEach(child -> collect(child, result));
    }
}
