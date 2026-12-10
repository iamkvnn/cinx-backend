package com.cinx.auth.identity.application;

import com.cinx.auth.account.application.IAccountRoles;
import com.cinx.auth.identity.application.command.BanUserCommand;
import com.cinx.auth.identity.application.command.UpdateStaffRolesCommand;
import com.cinx.auth.identity.application.event.AuthorizationChanged;
import com.cinx.auth.identity.application.query.IdentityAccountView;
import com.cinx.auth.identity.domain.AuthorizationRole;
import com.cinx.auth.identity.domain.IdentityAccount;
import com.cinx.auth.identity.domain.IdentityAccountRepository;
import com.cinx.auth.identity.domain.IdentityStatus;
import com.cinx.auth.session.application.ISessionService;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.common.logging.CorrelationContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Roles live in account_role and status and ban on the account. A status change that blocks sign-in also ends every
 * session. Each change records its audit entry and event in the same transaction; once it commits, the gateway
 * learns of it through {@link AuthorizationChanged}.
 */
@Service
@RequiredArgsConstructor
public class IdentityService implements IIdentityService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<AuthorizationRole> WORKFLOW_ROLES = EnumSet.of(AuthorizationRole.LEARNER,
            AuthorizationRole.INSTRUCTOR, AuthorizationRole.PLATFORM_ADMIN, AuthorizationRole.BREAK_GLASS_ADMIN);

    private final IdentityAccountRepository accounts;
    private final IAccountRoles roles;
    private final ISessionService sessions;
    private final AuthorizationAuditLog audits;
    private final IdentityEvents events;
    private final AuthorizationCatalog catalog;
    private final Clock clock;
    private final ApplicationEventPublisher publisher;

    @Override
    @Transactional(readOnly = true)
    public IdentityAccountView findAccount(String userId) {
        IdentityAccount account = accounts.findById(userId)
                .orElseThrow(() -> new NotFoundException("Identity account not found"));
        return currentView(account);
    }

    @Override
    @Transactional
    public IdentityAccountView ban(String userId, BanUserCommand command) {
        requireAllowedDuration(command);
        IdentityAccount account = lock(userId);
        account.setStatus(IdentityStatus.BANNED);
        account.setBanReason(command.reasonType().name());
        account.setBanDetails(command.details());
        account.setBanExpiresAt(command.durationDays() == null ? null : now().plusDays(command.durationDays()));
        sessions.revokeOthers(userId, null);
        return persistChange(account, "ACCOUNT_SUSPENDED", null);
    }

    @Override
    @Transactional
    public IdentityAccountView unban(String userId) {
        IdentityAccount account = lock(userId);
        // an unverified account stays unverified: lifting a ban must not skip the email code
        if (account.getStatus() == IdentityStatus.PENDING_VERIFICATION) return currentView(account);
        clearBan(account);
        return persistChange(account, "ACCOUNT_REACTIVATED", null);
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> findExpiredBans(int limit) {
        return accounts.findExpiredBans(now(), limit);
    }

    @Override
    @Transactional
    public void liftExpiredBan(String userId) {
        // an operator may have reactivated or re-banned the user since the job listed them
        IdentityAccount account = accounts.lockById(userId).orElse(null);
        if (account == null || account.getStatus() != IdentityStatus.BANNED
                || account.getBanExpiresAt() == null || account.getBanExpiresAt().isAfter(now())) return;
        clearBan(account);
        persistChange(account, "BAN_EXPIRED", null);
    }

    @Override
    @Transactional
    public IdentityAccountView promoteInstructor(String userId) {
        IdentityAccount account = lock(userId);
        if (roles.directRoles(userId).contains(AuthorizationRole.INSTRUCTOR.name())) return currentView(account);
        roles.addRoles(userId, Set.of(AuthorizationRole.INSTRUCTOR.name()));
        return persistChange(account, "ROLE_GRANTED", AuthorizationRole.INSTRUCTOR);
    }

    @Override
    @Transactional
    public IdentityAccountView terminateInstructor(String userId) {
        IdentityAccount account = lock(userId);
        if (!roles.directRoles(userId).contains(AuthorizationRole.INSTRUCTOR.name())) return currentView(account);
        roles.removeRoles(userId, Set.of(AuthorizationRole.INSTRUCTOR.name()));
        return persistChange(account, "ROLE_REVOKED", AuthorizationRole.INSTRUCTOR);
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> findUserIdsByPermission(String permission) {
        if (!permission.startsWith("learning.") && !permission.startsWith("notification.")) {
            throw new IllegalArgumentException("Permission is not allowlisted for recipient lookup");
        }
        Set<String> userIds = new LinkedHashSet<>();
        catalog.roles().stream()
                .filter(role -> catalog.effectivePermissions(Set.of(role)).contains(permission))
                .forEach(role -> userIds.addAll(roles.findActiveAccountIdsWithRole(role.name())));
        return List.copyOf(userIds);
    }

    @Override
    @Transactional
    public IdentityAccountView updateStaffRoles(String actorId, String userId, UpdateStaffRolesCommand command) {
        if (actorId.equals(userId)) throw new BadRequestException(ErrorCode.BAD_REQUEST, "Self role assignment is not allowed");
        if (command.roles().stream().anyMatch(WORKFLOW_ROLES::contains)) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "Requested role requires a dedicated approval workflow");
        }
        IdentityAccount account = lock(userId);
        Set<AuthorizationRole> held = known(roles.directRoles(userId));
        Set<AuthorizationRole> toAdd = EnumSet.noneOf(AuthorizationRole.class);
        Set<AuthorizationRole> toRemove = EnumSet.noneOf(AuthorizationRole.class);
        for (AuthorizationRole role : AuthorizationRole.values()) {
            if (WORKFLOW_ROLES.contains(role)) continue;
            boolean wanted = command.roles().contains(role);
            if (wanted && !held.contains(role)) toAdd.add(role);
            if (!wanted && held.contains(role)) toRemove.add(role);
        }
        if (toAdd.isEmpty() && toRemove.isEmpty()) return currentView(account);
        roles.addRoles(userId, names(toAdd));
        roles.removeRoles(userId, names(toRemove));
        return persistChange(account, "STAFF_ROLE_SET_UPDATED", null);
    }

    private IdentityAccountView persistChange(IdentityAccount account, String action, AuthorizationRole role) {
        account.markChanged(now());
        accounts.save(account);
        Set<AuthorizationRole> effective = known(roles.effectiveRoles(account.getUserId()));
        audits.append(new AuthorizationAuditEntry(UUID.randomUUID().toString(), "SYSTEM", "auth", account.getUserId(), action,
                role == null ? null : role.name(), snapshot(account, effective), catalog.policyVersion(),
                CorrelationContext.currentRequestId(), now()));
        events.authorizationChanged(account, effective);
        publisher.publishEvent(new AuthorizationChanged(account.getUserId(), account.getStatus(),
                account.getChangedAt().toInstant(ZoneOffset.UTC)));
        return toView(account, roles.emailOf(account.getUserId()).orElse(null), effective);
    }

    private String snapshot(IdentityAccount account, Set<AuthorizationRole> effective) {
        try {
            return JSON.writeValueAsString(Map.of(
                    "status", account.getStatus().name(),
                    "roles", effective.stream().map(Enum::name).sorted().toList(),
                    "changedAt", account.getChangedAt().toString()));
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException("Unable to serialize authorization audit snapshot", impossible);
        }
    }

    /** A reason with a maximum needs 1 to that many days; only a reason without one may be indefinite. */
    private static void requireAllowedDuration(BanUserCommand command) {
        Integer max = command.reasonType().getMaxDurationDays();
        Integer days = command.durationDays();
        if (days == null ? max != null : days < 1 || (max != null && days > max)) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, max == null
                    ? "Ban duration must be at least 1 day, or empty for an indefinite ban"
                    : "A " + command.reasonType() + " ban lasts 1 to " + max + " days");
        }
    }

    private static void clearBan(IdentityAccount account) {
        account.setStatus(IdentityStatus.ACTIVE);
        account.setBanReason(null);
        account.setBanDetails(null);
        account.setBanExpiresAt(null);
    }

    private LocalDateTime now() { return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC); }

    private IdentityAccount lock(String userId) {
        return accounts.lockById(userId).orElseThrow(() -> new NotFoundException("Identity account not found"));
    }

    private IdentityAccountView currentView(IdentityAccount account) {
        return toView(account, roles.emailOf(account.getUserId()).orElse(null),
                known(roles.effectiveRoles(account.getUserId())));
    }

    private static Set<AuthorizationRole> known(Set<String> names) {
        Set<AuthorizationRole> result = EnumSet.noneOf(AuthorizationRole.class);
        for (String name : names) {
            try {
                result.add(AuthorizationRole.valueOf(name));
            } catch (IllegalArgumentException unknown) {
                // a role outside the authorization catalog carries no permission here
            }
        }
        return result;
    }

    private static Set<String> names(Set<AuthorizationRole> values) {
        Set<String> result = new LinkedHashSet<>();
        values.forEach(role -> result.add(role.name()));
        return result;
    }

    private IdentityAccountView toView(IdentityAccount account, String email, Set<AuthorizationRole> roles) {
        return new IdentityAccountView(account.getUserId(), email, account.getStatus(),
                roles.stream().map(Enum::name).sorted().toList(), account.getBanExpiresAt(), account.getChangedAt());
    }
}
