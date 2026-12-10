package com.cinx.auth.identity.application;

import com.cinx.auth.account.application.IAccountRoles;
import com.cinx.auth.identity.application.command.BanUserCommand;
import com.cinx.auth.identity.application.command.UpdateStaffRolesCommand;
import com.cinx.auth.identity.application.event.AuthorizationChanged;
import com.cinx.auth.identity.domain.AuthorizationRole;
import com.cinx.auth.identity.domain.BanReasonType;
import com.cinx.auth.identity.domain.IdentityAccount;
import com.cinx.auth.identity.domain.IdentityAccountRepository;
import com.cinx.auth.identity.domain.IdentityStatus;
import com.cinx.auth.session.application.ISessionService;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdentityServiceTest {
    static final LocalDateTime NOW = LocalDateTime.of(2026, 8, 1, 0, 0);

    @Mock IdentityAccountRepository accounts;
    @Mock IAccountRoles roles;
    @Mock ISessionService sessions;
    @Mock AuthorizationAuditLog audits;
    @Mock IdentityEvents events;
    @Mock AuthorizationCatalog catalog;
    @Mock ApplicationEventPublisher publisher;
    IdentityService service;

    @BeforeEach
    void setUp() {
        service = new IdentityService(accounts, roles, sessions, audits, events, catalog,
                Clock.fixed(Instant.parse("2026-08-01T00:00:00Z"), ZoneOffset.UTC), publisher);
        lenient().when(roles.emailOf("user-1")).thenReturn(Optional.of("u@example.com"));
        lenient().when(roles.effectiveRoles("user-1")).thenReturn(Set.of("LEARNER"));
    }

    @Test
    void anAccountThatDoesNotExistIsNotFoundAndNothingIsStored() {
        when(accounts.lockById("ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.promoteInstructor("ghost")).isInstanceOf(NotFoundException.class);

        verify(accounts, never()).save(any());
        verify(roles, never()).addRoles(anyString(), any());
    }

    @Test
    void instructorGrantAddsTheRoleThenAuditsAndAnnouncesIt() {
        when(accounts.lockById("user-1")).thenReturn(Optional.of(account(IdentityStatus.ACTIVE, null)));
        when(roles.directRoles("user-1")).thenReturn(Set.of("LEARNER"));
        when(roles.effectiveRoles("user-1")).thenReturn(Set.of("LEARNER", "INSTRUCTOR"));

        var view = service.promoteInstructor("user-1");

        verify(roles).addRoles("user-1", Set.of("INSTRUCTOR"));
        ArgumentCaptor<AuthorizationAuditEntry> audit = ArgumentCaptor.forClass(AuthorizationAuditEntry.class);
        verify(audits).append(audit.capture());
        assertThat(audit.getValue().action()).isEqualTo("ROLE_GRANTED");
        assertThat(audit.getValue().roleCode()).isEqualTo("INSTRUCTOR");
        verify(events).authorizationChanged(any(), eq(EnumSet.of(AuthorizationRole.LEARNER, AuthorizationRole.INSTRUCTOR)));
        assertThat(view.roles()).containsExactly("INSTRUCTOR", "LEARNER");
        assertThat(view.changedAt()).isEqualTo(NOW);
        assertThat(view.email()).isEqualTo("u@example.com");
    }

    @Test
    void instructorGrantIsIdempotentWhenTheRoleIsAlreadyHeld() {
        when(accounts.lockById("user-1")).thenReturn(Optional.of(account(IdentityStatus.ACTIVE, null)));
        when(roles.directRoles("user-1")).thenReturn(Set.of("INSTRUCTOR"));

        service.promoteInstructor("user-1");

        verify(roles, never()).addRoles(anyString(), any());
        verify(accounts, never()).save(any());
        verifyNoInteractions(audits, events, publisher);
    }

    @Test
    void terminatingSomeoneWhoIsNotAnInstructorChangesNothing() {
        when(accounts.lockById("user-1")).thenReturn(Optional.of(account(IdentityStatus.ACTIVE, null)));
        when(roles.directRoles("user-1")).thenReturn(Set.of("LEARNER"));

        service.terminateInstructor("user-1");

        verify(roles, never()).removeRoles(anyString(), any());
        verify(accounts, never()).save(any());
    }

    @Test
    void terminatingAnInstructorRemovesTheRoleAndMarksTheChange() {
        when(accounts.lockById("user-1")).thenReturn(Optional.of(account(IdentityStatus.ACTIVE, null)));
        when(roles.directRoles("user-1")).thenReturn(Set.of("INSTRUCTOR"));

        var view = service.terminateInstructor("user-1");

        verify(roles).removeRoles("user-1", Set.of("INSTRUCTOR"));
        assertThat(view.changedAt()).isEqualTo(NOW);
    }

    @Test
    void suspensionRecordsTheBanAndEndsEverySession() {
        when(accounts.lockById("user-1")).thenReturn(Optional.of(account(IdentityStatus.ACTIVE, null)));

        var view = service.ban("user-1", new BanUserCommand(BanReasonType.SPAM, "links", 7));

        verify(sessions).revokeOthers("user-1", null);
        ArgumentCaptor<IdentityAccount> saved = ArgumentCaptor.forClass(IdentityAccount.class);
        verify(accounts).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(IdentityStatus.BANNED);
        assertThat(saved.getValue().getBanReason()).isEqualTo("SPAM");
        assertThat(saved.getValue().getBanExpiresAt()).isEqualTo(NOW.plusDays(7));
        assertThat(saved.getValue().getChangedAt()).isEqualTo(NOW);
        assertThat(view.status()).isEqualTo(IdentityStatus.BANNED);
        verify(publisher).publishEvent(new AuthorizationChanged("user-1", IdentityStatus.BANNED,
                Instant.parse("2026-08-01T00:00:00Z")));
    }

    @Test
    void aFailureWhileEndingSessionsStoresNothingAndAnnouncesNothing() {
        when(accounts.lockById("user-1")).thenReturn(Optional.of(account(IdentityStatus.ACTIVE, null)));
        org.mockito.Mockito.doThrow(new IllegalStateException("database down")).when(sessions).revokeOthers("user-1", null);

        assertThatThrownBy(() -> service.ban("user-1", new BanUserCommand(BanReasonType.POLICY_ABUSE, "links", null)))
                .isInstanceOf(IllegalStateException.class);

        verify(accounts, never()).save(any());
        verifyNoInteractions(audits, events, publisher);
    }

    @Test
    void aReasonWithAMaximumNeedsOneToThatManyDays() {
        for (Integer days : new Integer[]{null, 0, 8}) {
            assertThatThrownBy(() -> service.ban("user-1", new BanUserCommand(BanReasonType.SPAM, "links", days)))
                    .as("SPAM for %s days", days)
                    .isInstanceOf(BadRequestException.class);
        }
        verifyNoInteractions(sessions, publisher);
        verify(accounts, never()).lockById(anyString());
    }

    @Test
    void onlyAReasonWithoutAMaximumMayBeIndefinite() {
        when(accounts.lockById("user-1")).thenReturn(Optional.of(account(IdentityStatus.ACTIVE, null)));

        var view = service.ban("user-1", new BanUserCommand(BanReasonType.POLICY_ABUSE, "fraud", null));

        assertThat(view.banExpiresAt()).isNull();
        assertThatThrownBy(() -> service.ban("user-1", new BanUserCommand(BanReasonType.POLICY_ABUSE, "fraud", 0)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void anEndedBanIsLiftedAndAuditedAsExpired() {
        IdentityAccount banned = account(IdentityStatus.BANNED, NOW.minusDays(7));
        banned.setBanReason("SPAM");
        banned.setBanExpiresAt(NOW.minusMinutes(1));
        when(accounts.lockById("user-1")).thenReturn(Optional.of(banned));

        service.liftExpiredBan("user-1");

        assertThat(banned.getStatus()).isEqualTo(IdentityStatus.ACTIVE);
        assertThat(banned.getBanExpiresAt()).isNull();
        ArgumentCaptor<AuthorizationAuditEntry> audit = ArgumentCaptor.forClass(AuthorizationAuditEntry.class);
        verify(audits).append(audit.capture());
        assertThat(audit.getValue().action()).isEqualTo("BAN_EXPIRED");
        verify(publisher).publishEvent(new AuthorizationChanged("user-1", IdentityStatus.ACTIVE,
                Instant.parse("2026-08-01T00:00:00Z")));
    }

    @Test
    void aBanThatChangedSinceTheJobListedItIsLeftAlone() {
        IdentityAccount extended = account(IdentityStatus.BANNED, NOW.minusDays(7));
        extended.setBanExpiresAt(NOW.plusDays(3));
        when(accounts.lockById("user-1")).thenReturn(Optional.of(extended));
        when(accounts.lockById("user-2")).thenReturn(Optional.of(account(IdentityStatus.ACTIVE, NOW.minusHours(1))));
        IdentityAccount indefinite = account(IdentityStatus.BANNED, NOW.minusDays(7));
        when(accounts.lockById("user-3")).thenReturn(Optional.of(indefinite));

        service.liftExpiredBan("user-1");
        service.liftExpiredBan("user-2");
        service.liftExpiredBan("user-3");
        service.liftExpiredBan("ghost");

        verify(accounts, never()).save(any());
        verifyNoInteractions(audits, events, publisher);
    }

    @Test
    void expiredBansAreLookedUpAtTheServiceClock() {
        when(accounts.findExpiredBans(NOW, 100)).thenReturn(List.of("user-1"));

        assertThat(service.findExpiredBans(100)).containsExactly("user-1");
    }

    @Test
    void reactivationClearsTheBan() {
        IdentityAccount banned = account(IdentityStatus.BANNED, NOW.minusDays(1));
        banned.setBanReason("SPAM");
        banned.setBanExpiresAt(NOW.plusDays(3));
        when(accounts.lockById("user-1")).thenReturn(Optional.of(banned));

        service.unban("user-1");

        assertThat(banned.getStatus()).isEqualTo(IdentityStatus.ACTIVE);
        assertThat(banned.getBanReason()).isNull();
        assertThat(banned.getBanExpiresAt()).isNull();
        assertThat(banned.getChangedAt()).isEqualTo(NOW);
    }

    @Test
    void reactivatingAnUnverifiedAccountDoesNotSkipItsEmailCode() {
        IdentityAccount pending = account(IdentityStatus.PENDING_VERIFICATION, null);
        when(accounts.lockById("user-1")).thenReturn(Optional.of(pending));

        service.unban("user-1");

        assertThat(pending.getStatus()).isEqualTo(IdentityStatus.PENDING_VERIFICATION);
        verify(accounts, never()).save(any());
        verifyNoInteractions(audits, events, publisher);
    }

    @Test
    void staffRolesAreAddedAndTheUnlistedOnesRemovedLeavingWorkflowRolesAlone() {
        when(accounts.lockById("user-1")).thenReturn(Optional.of(account(IdentityStatus.ACTIVE, null)));
        when(roles.directRoles("user-1")).thenReturn(Set.of("INSTRUCTOR", "REPORT_ANALYST"));

        service.updateStaffRoles("admin", "user-1", new UpdateStaffRolesCommand(Set.of(AuthorizationRole.SUPPORT_AGENT)));

        verify(roles).addRoles("user-1", Set.of("SUPPORT_AGENT"));
        verify(roles).removeRoles("user-1", Set.of("REPORT_ANALYST"));
        verify(accounts).save(any());
    }

    @Test
    void staffRolesThatAreAlreadyAsRequestedChangeNothing() {
        when(accounts.lockById("user-1")).thenReturn(Optional.of(account(IdentityStatus.ACTIVE, null)));
        when(roles.directRoles("user-1")).thenReturn(Set.of("SUPPORT_AGENT"));

        service.updateStaffRoles("admin", "user-1", new UpdateStaffRolesCommand(Set.of(AuthorizationRole.SUPPORT_AGENT)));

        verify(roles, never()).addRoles(anyString(), any());
        verify(roles, never()).removeRoles(anyString(), any());
        verify(accounts, never()).save(any());
    }

    @Test
    void anAdminCannotChangeTheirOwnRoles() {
        assertThatThrownBy(() -> service.updateStaffRoles("user-1", "user-1",
                new UpdateStaffRolesCommand(Set.of(AuthorizationRole.SUPPORT_AGENT))))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(roles);
    }

    @Test
    void rolesThatNeedADedicatedWorkflowCannotBeSetThisWay() {
        assertThatThrownBy(() -> service.updateStaffRoles("admin", "user-1",
                new UpdateStaffRolesCommand(Set.of(AuthorizationRole.PLATFORM_ADMIN))))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(roles);
    }

    @Test
    void findAccountShowsStatusEmailAndEffectiveRoles() {
        when(accounts.findById("user-1")).thenReturn(Optional.of(account(IdentityStatus.ACTIVE, null)));

        var view = service.findAccount("user-1");

        assertThat(view.status()).isEqualTo(IdentityStatus.ACTIVE);
        assertThat(view.email()).isEqualTo("u@example.com");
        assertThat(view.roles()).containsExactly("LEARNER");
        assertThat(view.changedAt()).isNull();
    }

    @Test
    void findAccountOfAnUnknownUserIsNotFound() {
        when(accounts.findById("ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.findAccount("ghost")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void permissionMembersAreTheActiveHoldersOfEveryRoleThatGrantsIt() {
        when(catalog.roles()).thenReturn(Set.of(AuthorizationRole.CONTENT_REVIEWER, AuthorizationRole.PLATFORM_ADMIN,
                AuthorizationRole.LEARNER));
        when(catalog.effectivePermissions(any())).thenAnswer(call -> {
            Set<AuthorizationRole> held = call.getArgument(0);
            return held.contains(AuthorizationRole.LEARNER) ? Set.of() : Set.of("learning.course.review.any");
        });
        when(roles.findActiveAccountIdsWithRole("CONTENT_REVIEWER")).thenReturn(List.of("r1", "both"));
        when(roles.findActiveAccountIdsWithRole("PLATFORM_ADMIN")).thenReturn(List.of("both", "a1"));

        assertThat(service.findUserIdsByPermission("learning.course.review.any"))
                .containsExactlyInAnyOrder("r1", "both", "a1");
        verify(roles, never()).findActiveAccountIdsWithRole("LEARNER");
    }

    @Test
    void permissionMembersAreOnlyAnsweredForAllowlistedPermissions() {
        assertThatThrownBy(() -> service.findUserIdsByPermission("finance.payout.approve"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static IdentityAccount account(IdentityStatus status, LocalDateTime changedAt) {
        return IdentityAccount.builder().userId("user-1").status(status).changedAt(changedAt)
                .createdAt(NOW.minusDays(10)).updatedAt(NOW.minusDays(10)).version(1L).build();
    }
}
