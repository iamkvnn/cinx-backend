package com.cinx.user.profile.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.user.AbstractMySqlContainerTest;
import com.cinx.user.profile.application.command.CreateUserCommand;
import com.cinx.user.profile.application.command.InstructorApplicationCommand;
import com.cinx.user.profile.application.command.TerminatePartnershipCommand;
import com.cinx.user.profile.application.query.UserView;
import com.cinx.user.profile.domain.AccountType;
import com.cinx.user.profile.domain.InstructorApplicationStatus;
import com.cinx.user.profile.domain.PartnershipTerminationReasonType;
import com.cinx.user.profile.domain.User;
import com.cinx.user.shared.application.CvFiles;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * The instructor application life cycle over real MySQL: apply, approve, reject, terminate the partnership and apply
 * again, plus who counts as a verified instructor. Outgoing events and the file store are mocked.
 */
@Transactional
class InstructorApplicationIT extends AbstractMySqlContainerTest {

    @Autowired UserService users;
    @Autowired EntityManager em;

    @Test
    @Tag("TC-ADM-06-01")
    void anInstructorAccountStartsPendingAndApprovalVerifiesItAndClearsAnyEarlierReason() {
        String id = instructorAccount();
        assertThat(users.findByUserId(id).instructorApplicationStatus()).isEqualTo(InstructorApplicationStatus.PENDING);
        assertThat(users.checkInstructorVerified(id)).isFalse();

        users.verifyInstructor(id);
        em.flush();
        em.clear();

        UserView view = users.findByUserId(id);
        assertThat(view.instructorApplicationStatus()).isEqualTo(InstructorApplicationStatus.APPROVED);
        assertThat(view.isInstructorVerified()).isTrue();
        assertThat(view.instructorVerifiedAt()).isNotNull();
        assertThat(view.instructorApplicationRejectionReason()).isNull();
        assertThat(users.checkInstructorVerified(id)).isTrue();
    }

    @Test
    @Tag("TC-ADM-06-02")
    void rejectionKeepsTheTrimmedReasonAndTheAccountUnverified() {
        String id = instructorAccount();

        users.rejectInstructor(id, "  CV is not readable  ");
        em.flush();
        em.clear();

        UserView view = users.findByUserId(id);
        assertThat(view.instructorApplicationStatus()).isEqualTo(InstructorApplicationStatus.REJECTED);
        assertThat(view.instructorApplicationRejectionReason()).isEqualTo("CV is not readable");
        assertThat(view.isInstructorVerified()).isFalse();
        assertThat(users.checkInstructorVerified(id)).isFalse();
    }

    @Test
    @Tag("TC-ADM-06-02")
    void reviewingAnUnknownAccountIsNotFoundAndSendsNothing() {
        assertThatThrownBy(() -> users.verifyInstructor("missing-" + UUID.randomUUID())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> users.rejectInstructor("missing-" + UUID.randomUUID(), "x")).isInstanceOf(NotFoundException.class);

        verify(events, never()).publishInstructorVerified(org.mockito.ArgumentMatchers.any(User.class));
        verify(events, never()).publishInstructorRejected(org.mockito.ArgumentMatchers.any(User.class));
    }

    @Test
    @Tag("TC-ADM-06-03")
    void terminatingThePartnershipRemovesVerificationAndKeepsTheReasonWithABlankDetailAsNone() {
        String id = instructorAccount();
        users.verifyInstructor(id);

        users.terminatePartnership(id, new TerminatePartnershipCommand(PartnershipTerminationReasonType.POLICY_VIOLATION, "   "));
        em.flush();
        em.clear();

        UserView view = users.findByUserId(id);
        assertThat(view.isInstructorVerified()).isFalse();
        assertThat(view.isPartnershipTerminated()).isTrue();
        assertThat(view.partnershipTerminationReasonType()).isEqualTo(PartnershipTerminationReasonType.POLICY_VIOLATION);
        assertThat(view.partnershipTerminationReasonDetail()).isNull();
        assertThat(view.partnershipTerminatedAt()).isNotNull();
        assertThat(users.checkInstructorVerified(id)).isFalse();
    }

    @Test
    @Tag("TC-ADM-06-03")
    void aTerminatedInstructorCanApplyAgainAndTheOldVerdictIsCleared() {
        String id = instructorAccount();
        users.verifyInstructor(id);
        users.terminatePartnership(id, new TerminatePartnershipCommand(PartnershipTerminationReasonType.OTHER, "left"));
        em.flush();
        em.clear();

        UserView view = users.applyInstructor(id, new InstructorApplicationCommand(CvFiles.newKey(id), null));
        em.flush();
        em.clear();

        assertThat(view.instructorApplicationStatus()).isEqualTo(InstructorApplicationStatus.PENDING);
        UserView stored = users.findByUserId(id);
        assertThat(stored.isPartnershipTerminated()).isFalse();
        assertThat(stored.isInstructorVerified()).isFalse();
        assertThat(stored.instructorApplicationRejectionReason()).isNull();
    }

    @Test
    @Tag("TC-ADM-06-01")
    void applyingWhilePendingOrAlreadyVerifiedIsRefused() {
        String pending = instructorAccount();
        String verified = instructorAccount();
        users.verifyInstructor(verified);

        assertThatThrownBy(() -> users.applyInstructor(pending, null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> users.applyInstructor(verified, null)).isInstanceOf(BadRequestException.class);
    }

    @Test
    @Tag("TC-ADM-06-04")
    void aLearnerWithoutACvCannotApplyAndACvFromAnotherUsersFolderIsRefused() {
        String learner = learnerAccount(null);

        assertThatThrownBy(() -> users.applyInstructor(learner, null))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("CV is required");
        assertThatThrownBy(() -> users.applyInstructor(learner, new InstructorApplicationCommand(CvFiles.newKey("someone-else"), null)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("CV upload link");
    }

    @Test
    @Tag("TC-ADM-06-04")
    void aLearnerWithTheirOwnCvAppliesAndTheBioIsTrimmedButABlankBioKeepsTheOldOne() {
        String learner = learnerAccount(null);
        users.updateProfile(learner, new com.cinx.user.profile.application.command.UpdateProfileCommand(
                null, null, null, "Old bio", null, null, null));
        String key = CvFiles.newKey(learner);

        UserView applied = users.applyInstructor(learner, new InstructorApplicationCommand(key, "   "));
        em.flush();
        em.clear();

        assertThat(applied.instructorApplicationStatus()).isEqualTo(InstructorApplicationStatus.PENDING);
        assertThat(applied.hasCv()).isTrue();
        assertThat(users.findByUserId(learner).bio()).isEqualTo("Old bio");
    }

    @Test
    @Tag("TC-STU-12-01")
    void onlyAVerifiedAndNotTerminatedInstructorIsFoundByEmailAndTheMatchIgnoresCase() {
        String id = instructorAccount();
        String email = users.findByUserId(id).email();

        assertThatThrownBy(() -> users.lookupVerifiedInstructor(email)).isInstanceOf(NotFoundException.class);

        users.verifyInstructor(id);
        em.flush();
        em.clear();
        assertThat(users.lookupVerifiedInstructor(" " + email.toUpperCase() + " ").id()).isEqualTo(id);

        users.terminatePartnership(id, new TerminatePartnershipCommand(PartnershipTerminationReasonType.OTHER, null));
        em.flush();
        em.clear();
        assertThatThrownBy(() -> users.lookupVerifiedInstructor(email)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> users.lookupVerifiedInstructor("  ")).isInstanceOf(NotFoundException.class);
    }

    @Test
    @Tag("TC-ADM-06-04")
    void theApplicationListFiltersByStatusAndByVerification() {
        String pending = instructorAccount();
        String rejected = instructorAccount();
        users.rejectInstructor(rejected, "no");
        String approved = instructorAccount();
        users.verifyInstructor(approved);
        em.flush();
        em.clear();

        var pendingPage = users.findAll(1, 50, null, null, InstructorApplicationStatus.PENDING, null);
        var verifiedPage = users.findAll(1, 50, null, true, null, null);

        assertThat(pendingPage.content()).extracting(UserView::userId).contains(pending).doesNotContain(rejected, approved);
        assertThat(verifiedPage.content()).extracting(UserView::userId).contains(approved).doesNotContain(pending, rejected);
    }

    @Test
    @Tag("TC-ADM-06-01")
    void creatingAProfileWithAnEmailAlreadyInUseIsRefused() {
        String id = instructorAccount();
        String email = users.findByUserId(id).email();

        assertThatThrownBy(() -> users.createUser(new CreateUserCommand("u-" + UUID.randomUUID(), "Dup", email,
                AccountType.STUDENT, null, null, null, null)))
                .isInstanceOf(com.cinx.common.exception.AlreadyExistException.class);
    }

    private String instructorAccount() {
        String id = "u-" + UUID.randomUUID();
        users.createUser(new CreateUserCommand(id, "Teacher", id + "@example.com", AccountType.INSTRUCTOR, null, null, null, null));
        em.flush();
        em.clear();
        return id;
    }

    private String learnerAccount(String cvKey) {
        String id = "u-" + UUID.randomUUID();
        users.createUser(new CreateUserCommand(id, "Learner", id + "@example.com", AccountType.STUDENT, null, null, null, cvKey));
        em.flush();
        em.clear();
        return id;
    }
}
