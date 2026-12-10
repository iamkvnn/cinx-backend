package com.cinx.learning.lab.application;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ErrorCodedException;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.InstructorDirectory;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.catalog.application.query.UserView;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import com.cinx.learning.lab.application.query.LabReleaseView;
import com.cinx.learning.lab.application.query.LabReviewView;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabRecipe;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabReviewStatus;
import com.cinx.learning.shared.application.UpstreamCallException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The review state machine of a ROOT lab's release: submit, approve, reject, and what the queue shows. */
class LabReviewServiceTest {
    private static final String INSTRUCTOR = "instructor-1";
    private static final String ADMIN = "admin-1";
    private static final String COURSE = "course-1";
    private static final String LESSON = "lesson-stable-7";

    private final ObjectMapper json = new ObjectMapper();
    private final LabFakes.Labs labs = new LabFakes.Labs();
    private final LabFakes.Releases releases = new LabFakes.Releases();
    private final LabFakes.Attempts attempts = new LabFakes.Attempts();
    private final LabEnvironmentFakes.MutableClock clock = new LabEnvironmentFakes.MutableClock(Instant.parse("2026-11-15T08:00:00Z"));
    private final SubscriptionFeatureAccess features = mock(SubscriptionFeatureAccess.class);
    private final CatalogLookup catalogLookup = mock(CatalogLookup.class);
    private final InstructorDirectory instructors = mock(InstructorDirectory.class);
    private final LabEnvironmentFakes.Notifications notifications = new LabEnvironmentFakes.Notifications();
    private LabReleaseService releaseService;
    private LabReviewService reviews;
    private LabLesson lab;
    private int hashes;

    @BeforeEach
    void setUp() {
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(true);
        LabRootAccess rootAccess = new LabRootAccess(features, new LabEnvironmentCatalog(), clock);
        releaseService = new LabReleaseService(mock(ILessonService.class), labs, releases, attempts, new LabRuntimeCatalog(), run -> { }, rootAccess,
                json, clock);
        reviews = new LabReviewService(releases, labs, releaseService, catalogLookup, new LabNotificationEvents(notifications, labs, catalogLookup, clock),
                instructors, json, clock);
        when(catalogLookup.courses(anyCollection())).thenReturn(List.of(CourseInfo.builder().id(COURSE).title("Nginx from zero").build()));
        when(catalogLookup.readableLessons(COURSE)).thenReturn(List.of(LessonInfo.builder().stableId(LESSON).title("Reverse proxy").build()));
        when(catalogLookup.draftOfCourse(COURSE)).thenReturn(Optional.empty());
        when(instructors.getInstructorsByIds(anyList())).thenReturn(
                new ApiResponse<>(true, "ok", List.of(new UserView(INSTRUCTOR, "Linh Tran", "linh@example.com", null, null, null, null))));
        lab = labs.save(LabEnvironmentFixtures.environmentLab(LESSON, COURSE));
    }

    private LabRelease validated(LabMachineProfile profile) {
        lab.setMachineProfile(profile);
        lab.setSetupScript(profile == LabMachineProfile.ROOT ? LabEnvironmentFixtures.SECRET_SETUP : "");
        lab.setRecipe(new LabRecipe(List.of("curl"), List.of(new LabRecipe.Service("nginx", true)), List.of(), "echo learner-script"));
        lab.setDraftHash("hash-" + (++hashes));
        clock.advance(Duration.ofMinutes(1));
        LabRelease release = new LabEnvironmentSnapshots(releases, json, clock).create(lab, INSTRUCTOR, null);
        release.setStatus(LabReleaseStatus.VALIDATED);
        return releases.save(release);
    }

    private LabReleaseView publish(LabRelease release) {
        return releaseService.publish(INSTRUCTOR, COURSE, LESSON, release.getContentHash());
    }

    private LabRelease stored(LabRelease release) {
        return releases.rows.get(release.getId());
    }

    private static ErrorCode codeOf(Throwable t) {
        return ((ErrorCodedException) t).getErrorCode();
    }

    @Test
    void aStandardReleasePublishesAtOnceWithNoReview() {
        LabRelease release = validated(LabMachineProfile.STANDARD);

        LabReleaseView view = publish(release);

        assertThat(view.status()).isEqualTo(LabReleaseStatus.PUBLISHED);
        assertThat(view.reviewStatus()).isEqualTo(LabReviewStatus.NOT_REQUIRED);
        assertThat(lab.getCurrentReleaseId()).isEqualTo(release.getId());
        assertThat(stored(release).getReviewSubmittedAt()).isNull();
    }

    @Test
    void aRootReleaseWaitsForReviewAndLearnersKeepThePublishedVersion() {
        LabRelease first = validated(LabMachineProfile.STANDARD);
        publish(first);
        LabRelease second = validated(LabMachineProfile.ROOT);

        LabReleaseView view = publish(second);

        assertThat(view.status()).isEqualTo(LabReleaseStatus.VALIDATED);
        assertThat(view.reviewStatus()).isEqualTo(LabReviewStatus.PENDING_REVIEW);
        assertThat(view.publishedAt()).isNull();
        assertThat(lab.getCurrentReleaseId()).isEqualTo(first.getId());
        assertThat(stored(first).getStatus()).isEqualTo(LabReleaseStatus.PUBLISHED);
        assertThat(releases.findPublished(LESSON).orElseThrow().getId()).isEqualTo(first.getId());
        assertThat(stored(second).getReviewSubmittedBy()).isEqualTo(INSTRUCTOR);
        assertThat(stored(second).getReviewSubmittedAt()).isNotNull();
        assertThat(releaseService.history(LESSON)).extracting(LabReleaseView::reviewStatus)
                .containsExactly(LabReviewStatus.PENDING_REVIEW, LabReviewStatus.NOT_REQUIRED);
        assertThat(releaseService.history(LESSON)).extracting(LabReleaseView::version).containsExactly(2, 1);
    }

    @Test
    void releasingARootLabNeedsTheFeatureAndSubmittingTwiceChangesNothing() {
        LabRelease release = validated(LabMachineProfile.ROOT);
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(false);

        assertThatThrownBy(() -> publish(release)).isInstanceOf(ForbiddenException.class).satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED));
        assertThat(stored(release).getReviewStatus()).isEqualTo(LabReviewStatus.NOT_REQUIRED);
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(true);
        publish(release);
        var submittedAt = stored(release).getReviewSubmittedAt();
        clock.advance(Duration.ofHours(1));
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(false);

        assertThat(publish(release).reviewStatus()).isEqualTo(LabReviewStatus.PENDING_REVIEW);
        assertThat(stored(release).getReviewSubmittedAt()).isEqualTo(submittedAt);
    }

    @Test
    void aNewerSubmissionReplacesTheOneStillWaiting() {
        LabRelease older = validated(LabMachineProfile.ROOT);
        publish(older);
        LabRelease newer = validated(LabMachineProfile.ROOT);

        publish(newer);

        assertThat(stored(older).getStatus()).isEqualTo(LabReleaseStatus.REJECTED);
        assertThat(stored(older).getReviewStatus()).isEqualTo(LabReviewStatus.REJECTED);
        assertThat(stored(older).getReviewReason()).isEqualTo("Replaced by a newer submission");
        assertThat(stored(newer).getReviewStatus()).isEqualTo(LabReviewStatus.PENDING_REVIEW);
        assertThat(reviews.list(LabReviewStatus.PENDING_REVIEW, 1, 10).content()).extracting(LabReviewView::releaseId).containsExactly(newer.getId());
        assertThatThrownBy(() -> reviews.approve(ADMIN, older.getId())).isInstanceOf(ConflictException.class);
    }

    @Test
    void approvingPublishesTheReleaseRetiresThePreviousOneAndRecordsTheReviewer() {
        LabRelease first = validated(LabMachineProfile.STANDARD);
        publish(first);
        LabRelease second = validated(LabMachineProfile.ROOT);
        publish(second);
        clock.advance(Duration.ofHours(2));

        LabReviewView row = reviews.approve(ADMIN, second.getId());

        assertThat(row.reviewStatus()).isEqualTo(LabReviewStatus.APPROVED);
        assertThat(row.reviewerId()).isEqualTo(ADMIN);
        assertThat(row.reviewedAt()).isNotNull();
        assertThat(stored(second).getStatus()).isEqualTo(LabReleaseStatus.PUBLISHED);
        assertThat(stored(second).getPublishedAt()).isNotNull();
        assertThat(stored(first).getStatus()).isEqualTo(LabReleaseStatus.RETIRED);
        assertThat(lab.getCurrentReleaseId()).isEqualTo(second.getId());
        assertThat(releaseService.history(LESSON)).extracting(LabReleaseView::status).containsExactly(LabReleaseStatus.PUBLISHED, LabReleaseStatus.RETIRED);
        assertThat(notifications.sent).singleElement().isInstanceOfSatisfying(com.cinx.learning.lab.application.event.LabReviewDecided.class, e -> {
            assertThat(e.instructorId()).isEqualTo(stored(second).getReviewSubmittedBy());
            assertThat(e.decision()).isEqualTo("APPROVED");
            assertThat(e.reason()).isNull();
            assertThat(e.lessonTitle()).isEqualTo("Reverse proxy");
            assertThat(e.courseId()).isEqualTo(COURSE);
        });
    }

    @Test
    void rejectingKeepsTheReleaseFromLearnersAndStoresTheReason() {
        LabRelease first = validated(LabMachineProfile.STANDARD);
        publish(first);
        LabRelease second = validated(LabMachineProfile.ROOT);
        publish(second);

        LabReviewView row = reviews.reject(ADMIN, second.getId(), "  The setup script downloads from an unknown host  ");

        assertThat(row.reviewStatus()).isEqualTo(LabReviewStatus.REJECTED);
        assertThat(row.reviewReason()).isEqualTo("The setup script downloads from an unknown host");
        assertThat(row.reviewerId()).isEqualTo(ADMIN);
        assertThat(stored(second).getStatus()).isEqualTo(LabReleaseStatus.REJECTED);
        assertThat(lab.getCurrentReleaseId()).isEqualTo(first.getId());
        assertThat(stored(first).getStatus()).isEqualTo(LabReleaseStatus.PUBLISHED);
        var view = releaseService.history(LESSON).get(0);
        assertThat(view.reviewStatus()).isEqualTo(LabReviewStatus.REJECTED);
        assertThat(view.reviewReason()).isEqualTo("The setup script downloads from an unknown host");
        assertThatThrownBy(() -> publish(second)).isInstanceOf(ConflictException.class).satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.LAB_CHECK_NOT_PASSED));
        assertThat(notifications.sent).singleElement().isInstanceOfSatisfying(com.cinx.learning.lab.application.event.LabReviewDecided.class, e -> {
            assertThat(e.decision()).isEqualTo("REJECTED");
            assertThat(e.reason()).isEqualTo("The setup script downloads from an unknown host");
        });
    }

    @Test
    void aRejectionNeedsAReasonOfOneToAThousandCharacters() {
        LabRelease release = validated(LabMachineProfile.ROOT);
        publish(release);

        assertThatThrownBy(() -> reviews.reject(ADMIN, release.getId(), "  ")).isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.REJECTION_REASON_REQUIRED));
        assertThatThrownBy(() -> reviews.reject(ADMIN, release.getId(), null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> reviews.reject(ADMIN, release.getId(), "x".repeat(1001))).isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.VALIDATION_FAILED));
        assertThat(stored(release).getReviewStatus()).isEqualTo(LabReviewStatus.PENDING_REVIEW);
        assertThat(reviews.reject(ADMIN, release.getId(), "x".repeat(1000)).reviewStatus()).isEqualTo(LabReviewStatus.REJECTED);
    }

    @Test
    void onlyAPendingReleaseCanBeDecided409AndAnUnknownOneIs404() {
        LabRelease root = validated(LabMachineProfile.ROOT);
        publish(root);
        reviews.approve(ADMIN, root.getId());
        LabRelease standard = validated(LabMachineProfile.STANDARD);
        publish(standard);
        LabRelease rejected = validated(LabMachineProfile.ROOT);
        publish(rejected);
        reviews.reject(ADMIN, rejected.getId(), "no");

        for (LabRelease decided : List.of(root, standard, rejected)) {
            assertThatThrownBy(() -> reviews.approve(ADMIN, decided.getId())).isInstanceOf(ConflictException.class)
                    .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.LAB_REVIEW_NOT_PENDING));
            assertThatThrownBy(() -> reviews.reject(ADMIN, decided.getId(), "again")).isInstanceOf(ConflictException.class)
                    .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.LAB_REVIEW_NOT_PENDING));
        }
        assertThatThrownBy(() -> reviews.approve(ADMIN, "nope")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> reviews.reject(ADMIN, "nope", "x")).isInstanceOf(NotFoundException.class);
        assertThat(stored(rejected).getReviewReason()).isEqualTo("no");
    }

    @Test
    void theQueueListsOneStatusAtATimeOldestPendingFirstWithNamesAndTitles() {
        LabRelease a = validated(LabMachineProfile.ROOT);
        publish(a);
        clock.advance(Duration.ofMinutes(5));
        LabRelease b = validated(LabMachineProfile.ROOT);
        publishAfterSupersede(a, b);

        PageResult<LabReviewView> pending = reviews.list(LabReviewStatus.PENDING_REVIEW, 1, 10);

        assertThat(pending.totalElements()).isEqualTo(1);
        LabReviewView row = pending.content().get(0);
        assertThat(row.releaseId()).isEqualTo(b.getId());
        assertThat(row.courseId()).isEqualTo(COURSE);
        assertThat(row.courseTitle()).isEqualTo("Nginx from zero");
        assertThat(row.lessonId()).isEqualTo(LESSON);
        assertThat(row.lessonTitle()).isEqualTo("Reverse proxy");
        assertThat(row.instructorId()).isEqualTo(INSTRUCTOR);
        assertThat(row.instructorName()).isEqualTo("Linh Tran");
        assertThat(row.imageId()).isEqualTo("ubuntu-base");
        assertThat(row.submittedAt()).isNotNull();
        assertThat(row.version()).isEqualTo(2);
        assertThat(row.detail()).isNull();
        assertThat(reviews.list(LabReviewStatus.REJECTED, 1, 10).content()).extracting(LabReviewView::releaseId).containsExactly(a.getId());
        assertThat(reviews.list(LabReviewStatus.APPROVED, 1, 10).content()).isEmpty();
        assertThatThrownBy(() -> reviews.list(LabReviewStatus.NOT_REQUIRED, 1, 10)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> reviews.list(null, 1, 10)).isInstanceOf(BadRequestException.class);
    }

    private void publishAfterSupersede(LabRelease older, LabRelease newer) {
        publish(newer);
        assertThat(stored(older).getReviewStatus()).isEqualTo(LabReviewStatus.REJECTED);
    }

    @Test
    void thePendingQueueRunsOldestFirstAndPagesByTheGivenSize() {
        List<LabRelease> made = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            LabRelease r = validated(LabMachineProfile.ROOT);
            r.setReviewStatus(LabReviewStatus.PENDING_REVIEW);
            r.setReviewSubmittedBy(INSTRUCTOR);
            r.setReviewSubmittedAt(java.time.LocalDateTime.of(2026, 11, 15, 9, 0).plusMinutes(10 - i));
            made.add(releases.save(r));
        }

        PageResult<LabReviewView> first = reviews.list(LabReviewStatus.PENDING_REVIEW, 1, 2);
        PageResult<LabReviewView> second = reviews.list(LabReviewStatus.PENDING_REVIEW, 2, 2);

        assertThat(first.content()).extracting(LabReviewView::releaseId).containsExactly(made.get(2).getId(), made.get(1).getId());
        assertThat(second.content()).extracting(LabReviewView::releaseId).containsExactly(made.get(0).getId());
        assertThat(first.totalElements()).isEqualTo(3);
        assertThat(first.totalPages()).isEqualTo(2);
    }

    @Test
    void openingAReleaseShowsTheScriptsTheRecipeTheTasksAndThePreviousRelease() {
        LabRelease first = validated(LabMachineProfile.STANDARD);
        publish(first);
        LabRelease second = validated(LabMachineProfile.ROOT);
        publish(second);

        LabReviewView row = reviews.get(second.getId());

        assertThat(row.detail().statement()).isEqualTo("Put nginx in front of the app");
        assertThat(row.detail().setupScript()).isEqualTo(LabEnvironmentFixtures.SECRET_SETUP);
        assertThat(row.detail().recipe().learnerScript()).isEqualTo("echo learner-script");
        assertThat(row.detail().recipe().services()).extracting(LabRecipe.Service::id).containsExactly("nginx");
        assertThat(row.detail().steps()).extracting(LabReviewView.Step::id).containsExactly("install", "config", "serve");
        assertThat(row.detail().steps().get(0).checkScript()).contains(LabEnvironmentFixtures.SECRET_CHECK);
        assertThat(row.detail().steps().get(0).solveScript()).contains(LabEnvironmentFixtures.SECRET_SOLVE);
        assertThat(row.detail().previousReleaseId()).isEqualTo(first.getId());
    }

    @Test
    void aReleaseThatNeverNeededReviewIsNotInTheQueue() {
        LabRelease standard = validated(LabMachineProfile.STANDARD);
        publish(standard);

        assertThatThrownBy(() -> reviews.get(standard.getId())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> reviews.get("nope")).isInstanceOf(NotFoundException.class);
        for (LabReviewStatus status : List.of(LabReviewStatus.PENDING_REVIEW, LabReviewStatus.APPROVED, LabReviewStatus.REJECTED)) {
            assertThat(reviews.list(status, 1, 10).content()).isEmpty();
        }
    }

    @Test
    void theQueueStillListsWhenTheUserServiceIsDown() {
        LabRelease release = validated(LabMachineProfile.ROOT);
        publish(release);
        when(instructors.getInstructorsByIds(anyList())).thenThrow(new UpstreamCallException(false, new RuntimeException("down")));

        LabReviewView row = reviews.list(LabReviewStatus.PENDING_REVIEW, 1, 10).content().get(0);

        assertThat(row.instructorId()).isEqualTo(INSTRUCTOR);
        assertThat(row.instructorName()).isNull();
    }

    @Test
    void aLessonTitleComesFromTheDraftWhenTheCourseHasOne() {
        LabRelease release = validated(LabMachineProfile.ROOT);
        publish(release);
        when(catalogLookup.draftOfCourse(COURSE)).thenReturn(Optional.of(com.cinx.learning.catalog.application.query.CourseDraftInfo.builder().id("draft-1").courseId(COURSE).build()));
        when(catalogLookup.draftLessons("draft-1")).thenReturn(List.of(LessonInfo.builder().stableId(LESSON).title("Reverse proxy (new)").build()));

        assertThat(reviews.list(LabReviewStatus.PENDING_REVIEW, 1, 10).content().get(0).lessonTitle()).isEqualTo("Reverse proxy (new)");
    }
}
