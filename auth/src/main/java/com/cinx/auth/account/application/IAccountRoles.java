package com.cinx.auth.account.application;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Roles held in account_role, for the admin layer. Role names are the realm's (LEARNER, INSTRUCTOR, ...). */
public interface IAccountRoles {
    /** The account's email; empty when no such account exists. */
    Optional<String> emailOf(String accountId);

    /** Roles granted to the account itself. */
    Set<String> directRoles(String accountId);

    /** Direct roles plus every role they include. */
    Set<String> effectiveRoles(String accountId);

    void addRoles(String accountId, Set<String> roles);

    void removeRoles(String accountId, Set<String> roles);

    /** Active accounts that hold the role directly. */
    List<String> findActiveAccountIdsWithRole(String role);
}
