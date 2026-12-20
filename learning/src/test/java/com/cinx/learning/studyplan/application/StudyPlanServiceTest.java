package com.cinx.learning.studyplan.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.CurriculumLookup;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.catalog.application.query.SectionPlace;
import com.cinx.learning.catalog.application.query.VideoLessonInfo;
import com.cinx.learning.engagement.application.EngagementLookup;
import com.cinx.learning.enrollment.application.EnrollmentAccess;
import com.cinx.learning.lab.application.LabLookup;
import com.cinx.learning.learningpath.application.LearningPathLookup;
import com.cinx.learning.learningpath.application.query.LearningPathItemInfo;
import com.cinx.learning.learningpath.application.query.UserLearningPathInfo;
import com.cinx.learning.progress.application.ProgressLookup;
import com.cinx.learning.progress.application.query.CourseProgressInfo;
import com.cinx.learning.progress.application.query.LearningItemProgressInfo;
import com.cinx.learning.shared.domain.LearningPathStatus;
import com.cinx.learning.shared.domain.LessonType;
import com.cinx.learning.studyplan.application.command.UpsertStudyPlanCommand;
import com.cinx.learning.studyplan.application.query.StudyPlanView;
import com.cinx.learning.studyplan.domain.StudyPlan;
import com.cinx.learning.studyplan.domain.StudyPlanRepository;
import com.cinx.learning.studyplan.domain.StudyPlanSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Monday 21 Dec 2026, 09:00 in Asia/Ho_Chi_Minh: "today" of every test below. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StudyPlanServiceTest {
    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 21);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-21T02:00:00Z"), ZoneOffset.UTC);

    @Mock
    private LearningPathLookup learningPathLookup;
    @Mock
    private EngagementLookup engagementLookup;
    @Mock
    private CatalogLookup catalogLookup;
    @Mock
    private EnrollmentAccess enrollmentAccess;
    @Mock
    private ProgressLookup progressLookup;
    @Mock
    private StudyPlanRepository planRepository;
    @Mock
    private CurriculumLookup curriculum;
    @Mock
    private LabLookup labLookup;

    private StudyPlanService service;

    @BeforeEach
    void setUp() {
        service = new StudyPlanService(learningPathLookup, engagementLookup, catalogLookup, enrollmentAccess, progressLookup,
                planRepository, curriculum, mock(NextLessonResolver.class), labLookup, CLOCK);
        // one course of two lessons: a 10-minute video and an 8-minute article
        when(catalogLookup.readableLessonsOfCourses(anyCollection())).thenReturn(List.of(video("l1", "Biến và kiểu"), article("l2", "Đọc thêm")));
        when(curriculum.sectionPlaces(anyCollection())).thenReturn(Map.of("s1", new SectionPlace("s1", "sec-1", "Chương 1", "c1", "d1")));
        when(catalogLookup.videoLessons(anyCollection())).thenReturn(List.of(VideoLessonInfo.builder().lessonId("l1").duration(600).build()));
        when(catalogLookup.courses(anyCollection())).thenReturn(List.of(CourseInfo.builder().id("c1").title("Java nền tảng").build()));
        when(enrollmentAccess.entitledCourseIds(any(), anyCollection())).thenReturn(Set.of("c1"));
        when(planRepository.save(any(StudyPlan.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Tag("TC-LRN-01-01")
    @Test
    void aPlanShowsTheWeekWithDoneAndPlannedLessonsAndHowLateItIs() {
        StudyPlan plan = coursesPlan(30, Set.of());
        plan.setStartDate(LocalDate.of(2026, 12, 18));
        plan.setBaselineFinishDate(LocalDate.of(2026, 12, 19));
        // l1 was finished today (UTC 03:00 is 10:00 in Ho Chi Minh), so it counts as done on Monday
        when(planRepository.findByUserId("u")).thenReturn(Optional.of(plan));
        when(progressLookup.itemProgressOfUser(any(), anyList())).thenReturn(List.of(
                LearningItemProgressInfo.builder().itemId("l1").isCompleted(true)
                        .completedAt(LocalDateTime.of(2026, 12, 21, 3, 0)).build()));

        StudyPlanView view = service.get("u", MONDAY);

        assertThat(view.week().from()).isEqualTo(MONDAY);
        assertThat(view.week().to()).isEqualTo(MONDAY.plusDays(6));
        assertThat(view.week().days()).hasSize(7);
        assertThat(view.week().days().get(0).sessions())
                .extracting(StudyPlanView.Session::lessonId, StudyPlanView.Session::status)
                .containsExactly(tuple("l1", "DONE"), tuple("l2", "PLANNED"));
        assertThat(view.finishDate()).isEqualTo(MONDAY);
        assertThat(view.baselineFinishDate()).isEqualTo(LocalDate.of(2026, 12, 19));
        assertThat(view.lateDays()).isEqualTo(2);
        // the plan started on Friday 18th, so 18, 19 and 20 Dec count as missed; 14 to 17 are before it
        assertThat(view.missedDaysLastWeek()).isEqualTo(3);
        assertThat(view.remainingLessons()).isEqualTo(1);
    }

    @Tag("TC-LRN-01-02")
    @Test
    void withoutAPlanTheReadIsNotFound() {
        when(planRepository.findByUserId("u")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get("u", MONDAY)).isInstanceOf(NotFoundException.class);
    }

    @Tag("TC-LRN-01-01.1")
    @Test
    void savingAPlanFromTodayResetsTheLateBaselineAndDropsPastBusyDays() {
        StudyPlan stored = StudyPlan.builder().userId("u").source(StudyPlanSource.COURSES)
                .courseIds(new ArrayList<>(List.of("c9"))).freeDays("1111111").minutesPerDay(60)
                .startDate(LocalDate.of(2026, 11, 1)).baselineFinishDate(LocalDate.of(2026, 12, 1))
                .daysOff(new HashSet<>(Set.of(LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 25)))).build();
        when(planRepository.findByUserId("u")).thenReturn(Optional.of(stored));
        when(learningPathLookup.currentPath("u")).thenReturn(Optional.of(path("p1", "Lộ trình Java")));
        when(learningPathLookup.path("p1")).thenReturn(Optional.of(path("p1", "Lộ trình Java")));

        StudyPlanView view = service.upsert("u", new UpsertStudyPlanCommand(StudyPlanSource.PATH, null, List.of(1, 2, 3, 4, 5, 6, 7), 30));

        ArgumentCaptor<StudyPlan> saved = ArgumentCaptor.forClass(StudyPlan.class);
        verify(planRepository).save(saved.capture());
        assertThat(saved.getValue().getSource()).isEqualTo(StudyPlanSource.PATH);
        assertThat(saved.getValue().getPathId()).isEqualTo("p1");
        assertThat(saved.getValue().getDaysOff()).containsExactly(LocalDate.of(2026, 12, 25));
        // both lessons (10 + 8 minutes) fit today, so the new baseline is today's finish, not the old one
        assertThat(saved.getValue().getBaselineFinishDate()).isEqualTo(MONDAY);
        assertThat(view.baselineFinishDate()).isEqualTo(MONDAY);
        assertThat(view.lateDays()).isZero();
        assertThat(view.pathTitle()).isEqualTo("Lộ trình Java");
    }

    @Tag("TC-LRN-01-04")
    @Test
    void previewReturnsTheFinishDateWithoutSavingAnything() {
        when(planRepository.findByUserId("u")).thenReturn(Optional.empty());

        // 10 minutes a day: the video fills today, the 8-minute article moves to Tuesday
        var preview = service.preview("u", new UpsertStudyPlanCommand(StudyPlanSource.COURSES, List.of("c1"),
                List.of(1, 2, 3, 4, 5, 6, 7), 10));

        assertThat(preview.finishDate()).isEqualTo(MONDAY.plusDays(1));
        assertThat(preview.remainingMinutes()).isEqualTo(18);
        assertThat(preview.remainingLessons()).isEqualTo(2);
        verify(planRepository, never()).save(any());
    }

    @Tag("TC-LRN-01-03")
    @Test
    void aBusyDayMovesItsSessionsAndOnlyDatesWithinSixtyDaysAheadAreAccepted() {
        StudyPlan plan = coursesPlan(10, Set.of());
        when(planRepository.findByUserId("u")).thenReturn(Optional.of(plan));

        assertThatThrownBy(() -> service.addDayOff("u", MONDAY.minusDays(1)))
                .isInstanceOfSatisfying(BadRequestException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED));
        assertThatThrownBy(() -> service.addDayOff("u", MONDAY.plusDays(61)))
                .isInstanceOfSatisfying(BadRequestException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED));

        // the video fills Monday, the article was planned on Tuesday; a busy Tuesday moves it to Wednesday
        var moved = service.addDayOff("u", MONDAY.plusDays(1));

        assertThat(moved.moved()).isEqualTo(1);
        assertThat(moved.plan().week().days().get(1).dayOff()).isTrue();
        assertThat(moved.plan().week().days().get(1).sessions()).isEmpty();
        assertThat(moved.plan().week().days().get(2).sessions())
                .extracting(StudyPlanView.Session::lessonId).containsExactly("l2");
        assertThat(service.addDayOff("u", MONDAY.plusDays(60)).moved()).isZero();
        assertThat(plan.getDaysOff()).contains(MONDAY.plusDays(1), MONDAY.plusDays(60));
    }

    @Tag("TC-LRN-01-03.1")
    @Test
    void removingABusyDayPlansItsSessionsAgain() {
        StudyPlan plan = coursesPlan(10, Set.of(MONDAY.plusDays(1)));
        when(planRepository.findByUserId("u")).thenReturn(Optional.of(plan));

        StudyPlanView view = service.removeDayOff("u", MONDAY.plusDays(1));

        assertThat(view.week().days().get(1).dayOff()).isFalse();
        assertThat(view.week().days().get(1).sessions())
                .extracting(StudyPlanView.Session::lessonId).containsExactly("l2");
        assertThat(plan.getDaysOff()).isEmpty();
        verify(planRepository).save(plan);
    }

    // ----------------------------------------------------------------- fixtures

    /** A plan over course c1, every day free, the given minutes a day and busy days. */
    private static StudyPlan coursesPlan(int minutesPerDay, Set<LocalDate> daysOff) {
        return StudyPlan.builder().userId("u").source(StudyPlanSource.COURSES)
                .courseIds(new ArrayList<>(List.of("c1"))).freeDays("1111111").minutesPerDay(minutesPerDay)
                .startDate(LocalDate.of(2026, 12, 1)).daysOff(new HashSet<>(daysOff)).build();
    }

    private static LessonInfo video(String stableId, String title) {
        return LessonInfo.builder().stableId(stableId).title(title).lessonType(LessonType.VIDEO).sectionId("s1").build();
    }

    private static LessonInfo article(String stableId, String title) {
        return LessonInfo.builder().stableId(stableId).title(title).lessonType(LessonType.ARTICLE).sectionId("s1").build();
    }

    private static UserLearningPathInfo path(String id, String title) {
        return UserLearningPathInfo.builder().id(id).userId("u").title(title).status(LearningPathStatus.ACTIVE)
                .items(List.of(
                        LearningPathItemInfo.builder().courseId("c1").lessonId("l1").orderIndex(1).build(),
                        LearningPathItemInfo.builder().courseId("c1").lessonId("l2").orderIndex(2).build()))
                .build();
    }
}
