package com.cinx.learning.catalog.application;

import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseAccessPolicy;
import com.cinx.learning.catalog.domain.CourseAccessPolicyRepository;
import com.cinx.learning.catalog.domain.CourseInstructorMembership;
import com.cinx.learning.catalog.domain.CourseInstructorMembershipRepository;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.enrollment.application.EnrollmentAccess;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import com.cinx.learning.catalog.domain.CourseAccessModel;
import com.cinx.learning.shared.domain.CourseMembershipRole;
import com.cinx.learning.shared.domain.CourseMembershipStatus;
import com.cinx.learning.shared.domain.CoursePublishStatus;
import com.cinx.learning.shared.domain.CourseStatus;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CourseAccessRulesTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-07T03:00:00Z"), ZoneOffset.UTC);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 7, 3, 0);

    @Mock
    private EnrollmentAccess enrollment;
    @Mock
    private CourseRepository courses;
    @Mock
    private CourseInstructorMembershipRepository memberships;
    @Mock
    private CourseAccessPolicyRepository policies;
    @Mock
    private SubscriptionFeatureAccess features;

    private CourseAccessService service;
    private Course course;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        service = new CourseAccessService(enrollment, courses, memberships, policies, features, CLOCK);
        course = new Course();
        course.setId("c1");
        course.setInstructorId("owner");
        course.setStatus(CourseStatus.PUBLISHED);
        course.setPrice(BigDecimal.TEN);
        when(courses.findById("c1")).thenReturn(Optional.of(course));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void anUnpublishedCourseIsHiddenFromStrangersButNotFromItsOwner() {
        course.setStatus(CourseStatus.DRAFT);

        assertThatThrownBy(() -> service.ensureReadableCourse(null, "c1")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.ensureViewableCourse("stranger", "c1")).isInstanceOf(NotFoundException.class);
        assertThat(service.ensureReadableCourse("owner", "c1")).isSameAs(course);
        assertThat(service.ensureViewableCourse("owner", "c1")).isSameAs(course);
        assertThat(service.reviewableCourse("c1")).isSameAs(course);
    }

    @Test
    void managingNeedsMembershipOrTheAdminPermission() {
        assertThatThrownBy(() -> service.ensureManageableCourse("stranger", "c1")).isInstanceOf(ForbiddenException.class);
        assertThat(service.ensureManageableCourse("owner", "c1")).isSameAs(course);
        assertThat(service.canManageCourse("stranger", "c1")).isFalse();
        assertThat(service.canManageCourse("owner", "missing")).isFalse();

        admin("PERM_learning.course.update.any");
        assertThat(service.canManageCourse("stranger", "c1")).isTrue();
        assertThat(service.hasCourseCapability("stranger", course, CourseMembershipRole.OWNER)).isTrue();
        assertThat(service.isAdmin()).isTrue();
        assertThat(service.accessOf("stranger", course).canManage()).isTrue();
        assertThat(service.canReadCourse("stranger", course)).isTrue();
        assertThat(service.enrollmentByCourseId("stranger", List.of(course))).isEmpty();
    }

    @Test
    void membershipAndCapabilityLookupsTolerateMissingValues() {
        assertThat(service.isActiveMember(null, course)).isFalse();
        assertThat(service.isActiveMember("owner", (Course) null)).isFalse();
        assertThat(service.isActiveMember("owner", "missing")).isFalse();
        assertThat(service.isActiveMember("owner", (String) null)).isFalse();
        assertThat(service.isActiveMember("owner", "c1")).isTrue();
        assertThat(service.hasCourseCapability("owner", "missing", CourseMembershipRole.OWNER)).isFalse();
        assertThat(service.hasCourseCapability(null, "c1", CourseMembershipRole.OWNER)).isFalse();
        assertThat(service.hasCourseCapability("owner", "c1", CourseMembershipRole.OWNER)).isTrue();
        assertThat(service.hasCourseCapability(null, course, CourseMembershipRole.OWNER)).isFalse();
        assertThat(service.isAdmin()).isFalse();
    }

    @Test
    void aFreeCourseWithoutPolicyIsPublicAndAPaidOneNeedsAGrantOrSubscription() {
        course.setPrice(BigDecimal.ZERO);
        assertThat(service.canReadCourse(null, course)).isTrue();

        course.setPrice(BigDecimal.TEN);
        assertThat(service.canReadCourse(null, course)).isFalse();
        assertThat(service.canReadCourse("learner", course)).isFalse();

        course.setIsInSubscription(true);
        when(features.hasFeature("learner", "learning.subscription-catalog.access", NOW)).thenReturn(true);
        assertThat(service.canReadCourse("learner", course)).isTrue();

        course.setStatus(CourseStatus.DRAFT);
        assertThat(service.canReadCourse("learner", course)).isFalse();
    }

    @Test
    void aPolicyLimitsAccessToItsPeriodAndModel() {
        CourseAccessPolicy policy = policy(CourseAccessModel.SUBSCRIPTION_ONLY);
        when(features.hasFeature("learner", "feat", NOW)).thenReturn(true);
        assertThat(service.canReadCourse("learner", course)).isTrue();
        assertThat(service.canReadCourse(null, course)).isFalse();
        assertThat(service.canReadCourse("learner", course, Map.of())).isTrue();
        assertThat(service.canReadCourse(null, course, Map.of())).isFalse();
        assertThat(service.canReadCourse("owner", course, Map.of())).isTrue();

        policy.setEffectiveFrom(NOW.plusDays(1));
        assertThat(service.canReadCourse("learner", course)).isFalse();
        policy.setEffectiveFrom(null);
        policy.setEffectiveUntil(NOW);
        assertThat(service.canReadCourse("learner", course)).isFalse();
        policy.setEffectiveUntil(null);
        policy.setAccessModel(CourseAccessModel.PURCHASE_ONLY);
        assertThat(service.canReadCourse("learner", course)).isFalse();
        course.setStatus(CourseStatus.DRAFT);
        assertThat(service.canReadCourse(null, course)).isFalse();
    }

    @Test
    void withoutAPolicyTheEnrollmentMapReadFallsBackToTheLiveRule() {
        course.setPrice(null);

        assertThat(service.canReadCourse(null, course, Map.of())).isTrue();
    }

    @Test
    void subscriptionAccessIsOnlyForCoursesSoldThatWay() {
        assertThat(service.hasSubscriptionAccess(null, "c1")).isFalse();
        assertThat(service.hasSubscriptionAccess("learner", null)).isFalse();
        assertThat(service.hasSubscriptionAccess("learner", "missing")).isFalse();
        assertThat(service.hasSubscriptionAccess("learner", "c1")).isFalse();
        assertThat(service.accessOf("learner", course).hasSubscriptionAccess()).isFalse();

        CourseAccessPolicy policy = policy(CourseAccessModel.PURCHASE_OR_SUBSCRIPTION);
        when(features.hasFeature("learner", "feat", NOW)).thenReturn(true);
        assertThat(service.hasSubscriptionAccess("learner", "c1")).isTrue();
        assertThat(service.accessOf("learner", course).hasSubscriptionAccess()).isTrue();
        assertThat(service.accessOf(null, course).hasSubscriptionAccess()).isFalse();

        policy.setAccessModel(CourseAccessModel.PURCHASE_ONLY);
        assertThat(service.hasSubscriptionAccess("learner", "c1")).isFalse();
    }

    @Test
    void enrolmentIsAnActiveEnrolmentGrantOrEntitlement() {
        assertThat(service.isEnrolled(null, "c1")).isFalse();
        assertThat(service.isEnrolled("learner", "c1")).isFalse();
        assertThat(service.accessOf(null, course).isEnrolled()).isFalse();
        assertThat(service.accessOf("learner", course).isEnrolled()).isFalse();

        when(enrollment.isEntitled("learner", "c1")).thenReturn(true);
        assertThat(service.isEnrolled("learner", "c1")).isTrue();
        assertThat(service.accessOf("learner", course).isEnrolled()).isTrue();
    }

    @Test
    void theEnrollmentMapMarksEntitledGrantedAndEnrolledCoursesAndSkipsOwnedOnes() {
        Course owned = course;
        Course entitled = other("e");
        Course granted = other("g");
        Course none = other("n");
        when(enrollment.entitledCourseIds(eq("owner"), any())).thenReturn(java.util.Set.of("e"));
        when(enrollment.hasActiveGrant("owner", "g", NOW)).thenReturn(true);

        assertThat(service.enrollmentByCourseId("owner", List.of(owned, entitled, granted, none)))
                .containsOnly(Map.entry("e", true), Map.entry("g", true), Map.entry("n", false));
        assertThat(service.enrollmentByCourseId("owner", List.of(owned))).isEmpty();
        assertThat(service.enrollmentByCourseId(null, List.of(none))).isEmpty();
    }

    @Test
    void onlyAnActiveOwnerRowOrTheListedInstructorOwnsTheCourse() {
        assertThat(service.isCourseOwner("stranger", course)).isFalse();
        assertThat(service.isCourseOwner(null, course)).isFalse();
        assertThat(service.isCourseOwner("owner", course)).isTrue();

        member("owner", CourseMembershipRole.MANAGER, CourseMembershipStatus.ACTIVE);
        assertThat(service.isCourseOwner("owner", course)).isFalse();
    }

    @Test
    void editingIsBlockedForOutsidersAndArchivedOrWaitingCourses() {
        assertCode(() -> service.ensureEditableCourse("stranger", course), ErrorCode.NOT_RESOURCE_OWNER);
        assertCode(() -> service.ensureCurrentUserOwns("stranger", course), ErrorCode.NOT_RESOURCE_OWNER);
        service.ensureEditableCourse("owner", course);
        service.ensureCurrentUserOwns("owner", course);

        course.setPublishStatus(CoursePublishStatus.WAITING_APPROVAL);
        assertCode(() -> service.ensureEditableCourse("owner", course), ErrorCode.COURSE_WAITING_APPROVAL);
        course.setStatus(CourseStatus.ARCHIVED);
        assertCode(() -> service.ensureEditableCourse("owner", course), ErrorCode.COURSE_ARCHIVED);
        assertCode(() -> service.ensureCanSubmitCourse("owner", course), ErrorCode.COURSE_ARCHIVED);
    }

    @Test
    void submittingArchivingAndTeamManagementAreRoleGated() {
        assertCode(() -> service.ensureCanSubmitCourse("stranger", course), ErrorCode.INSTRUCTOR_ACCESS_REQUIRED);
        assertCode(() -> service.ensureCanArchiveCourse("stranger", course), ErrorCode.INSTRUCTOR_ACCESS_REQUIRED);
        assertCode(() -> service.ensureCanManageTeam("stranger", course), ErrorCode.INSTRUCTOR_ACCESS_REQUIRED);

        service.ensureCanSubmitCourse("owner", course);
        service.ensureCanArchiveCourse("owner", course);
        service.ensureCanManageTeam("owner", course);
    }

    private Course other(String id) {
        Course other = new Course();
        other.setId(id);
        other.setInstructorId("someone");
        return other;
    }

    private CourseAccessPolicy policy(CourseAccessModel model) {
        CourseAccessPolicy policy = new CourseAccessPolicy();
        policy.setAccessModel(model);
        policy.setSubscriptionFeatureKey("feat");
        when(policies.findById("c1")).thenReturn(Optional.of(policy));
        return policy;
    }

    private void member(String userId, CourseMembershipRole role, CourseMembershipStatus status) {
        CourseInstructorMembership membership = new CourseInstructorMembership();
        membership.setRole(role);
        membership.setStatus(status);
        when(memberships.findByCourseIdAndInstructorId("c1", userId)).thenReturn(Optional.of(membership));
    }

    private void admin(String authority) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("admin", "n/a", authority));
    }

    private static void assertCode(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOf(ForbiddenException.class).extracting("errorCode").isEqualTo(code);
    }
}
