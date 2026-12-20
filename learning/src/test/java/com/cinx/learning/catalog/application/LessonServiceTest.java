package com.cinx.learning.catalog.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.command.CreateLessonCommand;
import com.cinx.learning.catalog.application.command.MoveLessonCommand;
import com.cinx.learning.catalog.application.command.UpdateLessonCommand;
import com.cinx.learning.catalog.application.event.LessonDeletedEvent;
import com.cinx.learning.catalog.application.mapper.LessonMapper;
import com.cinx.learning.progress.application.IPrerequisiteService;
import com.cinx.learning.catalog.application.query.LessonView;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseDraft;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.catalog.domain.Lesson;
import com.cinx.learning.catalog.domain.LessonRepository;
import com.cinx.learning.catalog.domain.Section;
import com.cinx.learning.catalog.domain.SectionRepository;
import com.cinx.learning.shared.domain.CourseStatus;
import com.cinx.learning.shared.domain.LessonType;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LessonServiceTest {
    @Mock
    private CourseRepository courseRepository;
    @Mock
    private LessonRepository lessonRepository;
    @Mock
    private SectionRepository sectionRepository;
    @Mock
    private ICourseDraftService courseDraftService;
    @Mock
    private ISectionService sectionService;
    @Mock
    private LessonMapper lessonMapper;
    @Mock
    private IPrerequisiteService prerequisiteService;
    @Mock
    private ICourseAccessService courseAccessService;
    @Mock
    private CourseEvents courseEvents;

    @InjectMocks
    private LessonService service;

    private Course course;
    private Section section;

    @BeforeEach
    void setUp() {
        course = new Course();
        course.setId("c");
        course.setStatus(CourseStatus.PUBLISHED);
        section = section("s", "sec");
        when(courseRepository.findById("c")).thenReturn(Optional.of(course));
        when(sectionService.editableSection("c", "sec")).thenReturn(section);
    }

    @Test
    void lessonIdListsFollowTheCourseStatus() {
        Lesson lesson = lesson("l1", "s", 1);
        when(lessonRepository.findPublishedByCourse("c")).thenReturn(List.of(lesson));
        when(lessonRepository.findEnrolledReadableByCourse("c")).thenReturn(List.of(lesson));

        assertThat(service.getLessonIdsByCourseId("c")).containsExactly("l1");
        course.setStatus(CourseStatus.ARCHIVED);
        assertThat(service.getEnrolledLessonIdsByCourseId("c")).containsExactly("l1");
        assertThatThrownBy(() -> service.getLessonIdsByCourseId("c")).isInstanceOf(NotFoundException.class);
        course.setStatus(CourseStatus.DRAFT);
        assertThatThrownBy(() -> service.getEnrolledLessonIdsByCourseId("c")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.getEnrolledLessonByCourseIdAndLessonId("c", "l1")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void aLessonIsReadOnlyByThoseWhoMayReadTheCourse() {
        Lesson lesson = lesson("l1", "s", 1);
        LessonView view = mock(LessonView.class);
        when(lessonRepository.findEnrolledReadableByCourse("c")).thenReturn(List.of(lesson));
        when(lessonMapper.toResponse(lesson)).thenReturn(view);
        when(courseAccessService.canReadCourse("u", course)).thenReturn(true);

        assertThat(service.getUserReadableLessonByCourseIdAndLessonId("u", "c", "l1")).isSameAs(view);
        assertThat(service.getEnrolledLessonByCourseIdAndLessonId("c", "l1")).isSameAs(view);
        assertThatThrownBy(() -> service.getUserReadableLessonByCourseIdAndLessonId("u", "c", "gone"))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.getUserReadableLessonByCourseIdAndLessonId("other", "c", "l1"))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void lessonMembershipAndTypeAreChecked() {
        Lesson lesson = lesson("l1", "s", 1);
        when(lessonRepository.findByCourseAndStableId("c", "l1")).thenReturn(List.of(lesson));
        when(lessonRepository.findBySectionAndStableId("s", "l1")).thenReturn(Optional.of(lesson));

        service.ensureLessonInstructor("u", "c", "l1", LessonType.VIDEO);
        verify(courseAccessService).ensureEditableCourse("u", course);
        assertThat(service.getForUpdate("c", "sec", "l1", LessonType.VIDEO)).isSameAs(lesson);
        assertThatThrownBy(() -> service.getForUpdate("c", "sec", "l1", LessonType.QUIZ)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.getForUpdate("c", "sec", "x", null)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.ensureLessonBelongsToCourse("c", "l1", LessonType.QUIZ)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.ensureLessonBelongsToCourse("c", "x", null)).isInstanceOf(NotFoundException.class);

        when(lessonRepository.isAccessibleByInstructor("l1", "u")).thenReturn(true);
        assertThat(service.isLessonInstructor("l1", "u")).isTrue();
        assertThat(service.isLessonInstructor("l1", null)).isFalse();
    }

    @Test
    void creatingALessonAppendsItAfterTheLastOneAndMarksAiWork() {
        Lesson model = new Lesson();
        model.setLessonType(LessonType.VIDEO);
        CreateLessonCommand command = new CreateLessonCommand("T", 1L, LessonType.VIDEO, true, java.util.Arrays.asList("p", "p", null), true);
        when(lessonRepository.findByDraft("d")).thenReturn(List.of(lesson("p", "s", 1)));
        when(lessonRepository.maxOrderIndexOfSection("s")).thenReturn(1024);
        when(lessonMapper.toModel(command)).thenReturn(model);

        service.createLesson("u", "c", "sec", command);

        assertThat(model.getOrderIndex()).isEqualTo(2048);
        assertThat(model.getSectionId()).isEqualTo("s");
        assertThat(model.getStableId()).isNotBlank();
        assertThat(model.getPrerequisiteIds()).containsExactly("p");
        verify(lessonRepository).save(model);
        verify(courseDraftService).markAiAssisted(course);
    }

    @Test
    void onlyArticlesAndVideosMayBePreviewed() {
        Lesson model = new Lesson();
        model.setLessonType(LessonType.QUIZ);
        CreateLessonCommand command = new CreateLessonCommand("T", 1L, LessonType.QUIZ, true, null, null);
        when(lessonMapper.toModel(command)).thenReturn(model);
        model.setIsPreview(true);

        assertCode(() -> service.createLesson("u", "c", "sec", command), ErrorCode.LESSON_TYPE_INVALID);
        verify(lessonRepository, never()).save(any());
    }

    @Test
    void prerequisitesMustExistInTheDraftAndNeverLoop() {
        Lesson target = lesson("t", "s", 1);
        Lesson dependent = lesson("d1", "s", 2);
        dependent.setPrerequisiteIds(new ArrayList<>(List.of("d2")));
        Lesson last = lesson("d2", "s", 3);
        last.setPrerequisiteIds(new ArrayList<>(List.of("t")));
        when(lessonRepository.findBySectionAndStableId("s", "t")).thenReturn(Optional.of(target));
        when(sectionRepository.findById("s")).thenReturn(Optional.of(section));
        when(lessonRepository.findByDraft("d")).thenReturn(List.of(target, dependent, last));

        assertCode(() -> update(List.of("t")), ErrorCode.LESSON_PREREQUISITE_INVALID);
        assertCode(() -> update(List.of("missing")), ErrorCode.LESSON_PREREQUISITE_INVALID);
        assertCode(() -> update(List.of("d1")), ErrorCode.LESSON_PREREQUISITE_CYCLE);

        dependent.setPrerequisiteIds(null);
        update(List.of("d1"));
        assertThat(target.getPrerequisiteIds()).containsExactly("d1");
        verify(lessonRepository).save(target);

        when(sectionRepository.findById("s")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> update(List.of())).isInstanceOf(NotFoundException.class);
    }

    @Test
    void deletingALessonPublishesItsType() {
        Lesson lesson = lesson("l1", "s", 1);
        when(lessonRepository.findBySectionAndStableId("s", "l1")).thenReturn(Optional.of(lesson));

        service.deleteLesson("u", "c", "sec", "l1");

        verify(lessonRepository).delete(lesson);
        ArgumentCaptor<LessonDeletedEvent> event = ArgumentCaptor.forClass(LessonDeletedEvent.class);
        verify(courseEvents).publishLessonDeleted(event.capture());
        assertThat(event.getValue()).isEqualTo(new LessonDeletedEvent("c", "l1", "VIDEO"));
    }

    @Test
    void movingBetweenSectionsTakesTheMidpointOfItsNeighbours() {
        Lesson moved = lesson("m", "s", 1024);
        draft(moved, lesson("a", "t", 1024), lesson("b", "t", 2048));

        service.moveLesson("u", "c", "m", new MoveLessonCommand("tgt", "a", "b"));

        assertThat(moved.getSectionId()).isEqualTo("t");
        assertThat(moved.getOrderIndex()).isEqualTo(1536);
        verify(lessonRepository).save(moved);
    }

    @Test
    void movingToTheSamePlaceSavesNothing() {
        Lesson moved = lesson("m", "t", 2048);
        draft(moved, lesson("a", "t", 1024));
        when(sectionRepository.findById("t")).thenReturn(Optional.of(section("t", "tgt")));

        service.moveLesson("u", "c", "m", new MoveLessonCommand("tgt", "a", null));

        verify(lessonRepository, never()).save(any());
    }

    @Test
    void movingWhereThereIsNoGapRenumbersTheSection() {
        Lesson moved = lesson("m", "s", 5);
        Lesson a = lesson("a", "t", 1);
        Lesson b = lesson("b", "t", 2);
        draft(moved, a, b);

        service.moveLesson("u", "c", "m", new MoveLessonCommand("tgt", "a", "b"));

        assertThat(List.of(a.getOrderIndex(), moved.getOrderIndex(), b.getOrderIndex())).containsExactly(1024, 2048, 3072);
        verify(lessonRepository).saveAll(List.of(a, moved, b));
    }

    @Test
    void aMoveNeedsASectionAndLessonOfTheDraft() {
        draft(lesson("m", "s", 1));

        assertCode(() -> service.moveLesson("u", "c", "m", new MoveLessonCommand("nope", null, null)), ErrorCode.LESSON_ORDER_INVALID);
        assertThatThrownBy(() -> service.moveLesson("u", "c", "x", new MoveLessonCommand("tgt", null, null)))
                .isInstanceOf(NotFoundException.class);
        when(sectionRepository.findById("s")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.moveLesson("u", "c", "m", new MoveLessonCommand("tgt", null, null)))
                .isInstanceOf(NotFoundException.class);
    }

    private void draft(Lesson moved, Lesson... targets) {
        CourseDraft draft = new CourseDraft();
        draft.setId("d");
        Section target = section("t", "tgt");
        when(courseDraftService.getOrCreateDraft(course)).thenReturn(draft);
        when(sectionRepository.findDraftByDraftForUpdate("d")).thenReturn(List.of(section, target));
        when(lessonRepository.findDraftLessonForUpdate("d", moved.getStableId())).thenReturn(Optional.of(moved));
        when(sectionRepository.findById("s")).thenReturn(Optional.of(section));
        List<Lesson> affected = new ArrayList<>(List.of(targets));
        affected.add(moved);
        when(lessonRepository.findBySectionIdsForUpdate(any())).thenReturn(affected);
    }

    private void update(List<String> prerequisites) {
        service.updateLesson("u", "c", "sec", "t", new UpdateLessonCommand("T", 1L, false, prerequisites));
    }

    @Test
    @Tag("TC-LRN-04-05")
    void aLearnerWithAMissingPrerequisiteIsLockedOutWithTheMissingIds() {
        Lesson lesson = lesson("l1", "s", 1);
        lesson.setPrerequisiteIds(List.of("p1"));
        CourseAccess access = mock(CourseAccess.class);
        when(access.canRead()).thenReturn(true);
        when(access.isEnrolled()).thenReturn(true);
        when(courseAccessService.accessOf("u", course)).thenReturn(access);
        when(lessonRepository.findReadableByCourseAndStableId("c", "l1")).thenReturn(List.of(lesson));
        when(prerequisiteService.missing("u", "c", "l1")).thenReturn(List.of("p1"));

        assertThatThrownBy(() -> service.ensureCanReadLessonContent("u", "c", "l1", null))
                .isInstanceOfSatisfying(ForbiddenException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LESSON_LOCKED);
                    assertThat(ex.getProperties()).containsEntry("missingPrerequisiteIds", List.of("p1"));
                });
    }

    @Test
    @Tag("TC-LRN-04-06")
    void previewAdminAndCourseTeamAreNotLockedByPrerequisites() {
        Lesson lesson = lesson("l1", "s", 1);
        lesson.setPrerequisiteIds(List.of("p1"));
        when(lessonRepository.findReadableByCourseAndStableId("c", "l1")).thenReturn(List.of(lesson));

        CourseAccess reader = mock(CourseAccess.class);
        when(reader.canRead()).thenReturn(true);
        when(courseAccessService.accessOf("u", course)).thenReturn(reader);
        lesson.setIsPreview(true);
        service.ensureCanReadLessonContent("u", "c", "l1", null);

        CourseAccess admin = mock(CourseAccess.class);
        when(admin.canRead()).thenReturn(true);
        when(admin.isAdmin()).thenReturn(true);
        when(courseAccessService.accessOf("u", course)).thenReturn(admin);
        lesson.setIsPreview(false);
        service.ensureCanReadLessonContent("u", "c", "l1", null);

        CourseAccess member = mock(CourseAccess.class);
        when(member.canRead()).thenReturn(true);
        when(member.isActiveMember()).thenReturn(true);
        when(courseAccessService.accessOf("u", course)).thenReturn(member);
        service.ensureCanReadLessonContent("u", "c", "l1", null);

        verify(prerequisiteService, never()).missing(any(), any(), any());
    }

    private static Section section(String id, String stableId) {
        Section section = new Section();
        section.setId(id);
        section.setStableId(stableId);
        section.setDraftId("d");
        return section;
    }

    private static Lesson lesson(String stableId, String sectionId, int order) {
        Lesson lesson = new Lesson();
        lesson.setStableId(stableId);
        lesson.setSectionId(sectionId);
        lesson.setOrderIndex(order);
        lesson.setLessonType(LessonType.VIDEO);
        return lesson;
    }

    private static void assertCode(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOf(BadRequestException.class).extracting("errorCode").isEqualTo(code);
    }
}
