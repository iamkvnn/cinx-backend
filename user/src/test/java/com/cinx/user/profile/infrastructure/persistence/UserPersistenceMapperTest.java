package com.cinx.user.profile.infrastructure.persistence;

import com.cinx.user.profile.domain.Gender;
import com.cinx.user.profile.domain.InstructorApplicationStatus;
import com.cinx.user.profile.domain.PartnershipTerminationReasonType;
import com.cinx.user.profile.domain.User;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class UserPersistenceMapperTest {
    private final UserPersistenceMapper mapper = new UserPersistenceMapperImpl();
    private final LocalDateTime t = LocalDateTime.of(2026, 3, 4, 5, 6);

    private User.UserBuilder fullUser() {
        return User.builder().id("row-1").version(7L).userId("u1").email("a@x.io").name("Ann").gender(Gender.FEMALE)
                .isInstructorVerified(true).avatarFileKey("avk").avatarUrl("avu").phoneNumber("09").bio("bio")
                .lastAccessAt(t).instructorVerifiedAt(t).partnershipTerminatedAt(t)
                .partnershipTerminationReasonType(PartnershipTerminationReasonType.INACTIVE_INSTRUCTOR)
                .partnershipTerminationReasonDetail("quiet").isReceivePushNotification(true).isPartnershipTerminated(true)
                .effectsEnabled(false).cvFileKey("cvk").cvUrl("cvu").instructorApplicationStatus(InstructorApplicationStatus.PENDING)
                .instructorApplicationSubmittedAt(t).instructorApplicationReviewedAt(t).instructorApplicationRejectionReason("r")
                .onboardingIdempotencyKey("idem").onboardingRequestFingerprint("fp").createdAt(t).updatedAt(t);
    }

    @Test
    void domainRoundTripsThroughTheEntity() {
        User user = fullUser().build();

        User back = mapper.toDomain(mapper.toEntity(user));

        assertThat(back).usingRecursiveComparison().isEqualTo(user);
    }

    @Test
    void auditAuthorsAreNeverSetFromTheDomain() {
        UserJpaEntity entity = mapper.toEntity(fullUser().build());

        assertThat(entity.getCreatedBy()).isNull();
        assertThat(entity.getUpdatedBy()).isNull();
    }

    @Test
    void updateKeepsTheRowsKeyVersionIdentityAndAuditColumns() {
        UserJpaEntity row = UserJpaEntity.builder().userId("original").email("old@x.io").name("Old").build();
        row.setId("row-9");
        row.setVersion(3L);
        row.setCreatedAt(t.minusYears(1));
        row.setCreatedBy("system");

        mapper.update(row, fullUser().userId("other").build());

        assertThat(row.getId()).isEqualTo("row-9");
        assertThat(row.getVersion()).isEqualTo(3L);
        assertThat(row.getUserId()).isEqualTo("original");
        assertThat(row.getCreatedAt()).isEqualTo(t.minusYears(1));
        assertThat(row.getCreatedBy()).isEqualTo("system");
        assertThat(row.getName()).isEqualTo("Ann");
        assertThat(row.getEmail()).isEqualTo("a@x.io");
        assertThat(row.getInstructorApplicationStatus()).isEqualTo(InstructorApplicationStatus.PENDING);
    }

    @Test
    void nullsMapToNull() {
        assertThat(mapper.toEntity(null)).isNull();
        assertThat(mapper.toDomain(null)).isNull();
    }
}
