package com.cinx.learning.lab.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cinx.common.exception.AlreadyExistException;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.learning.AbstractMySqlContainerTest;
import com.cinx.learning.catalog.application.ICourseDraftService;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.catalog.application.ISectionService;
import com.cinx.learning.catalog.application.command.CreateLessonCommand;
import com.cinx.learning.catalog.application.command.CreateSectionCommand;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.lab.application.command.CreateLabCommand;
import com.cinx.learning.lab.application.command.SaveLabDraftCommand;
import com.cinx.learning.lab.domain.LabHint;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabTestCase;
import com.cinx.learning.shared.domain.CourseStatus;
import com.cinx.learning.shared.domain.LessonType;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * A code lab's draft on real MySQL: one lab per lesson, and a save replaces the languages, cases and hints so the old
 * rows are gone and the kept ones keep their ids. Running the lab belongs to the runner and is not part of this test.
 */
@Transactional
class LabDraftIT extends AbstractMySqlContainerTest {
    @Autowired ILabAuthoringService authoring;
    @Autowired LabLessonRepository labs;
    @Autowired CourseRepository courses;
    @Autowired ICourseDraftService drafts;
    @Autowired ISectionService sections;
    @Autowired ILessonService lessons;
    @Autowired EntityManager em;

    private String teacher;
    private String courseId;
    private String lessonId;
    private String runtimeId;

    @BeforeEach
    void aLabLesson() {
        teacher = "teacher-" + UUID.randomUUID();
        Course course = new Course();
        course.setTitle("lab-" + UUID.randomUUID());
        course.setDescription("lab");
        course.setStatus(CourseStatus.DRAFT);
        course.setPrice(new BigDecimal("100000"));
        course.setDuration(30L);
        course.setHasCertificate(false);
        course.setInstructorId(teacher);
        course = courses.save(course);
        courseId = course.getId();
        drafts.getOrCreateDraft(course);
        String section = sections.createSection(teacher, courseId, new CreateSectionCommand("S", null, 10L, false)).id();
        lessonId = lessons.createLesson(teacher, courseId, section,
                new CreateLessonCommand("lab", 20L, LessonType.LAB, false, null, false)).id();
        runtimeId = authoring.runtimes().get(0).id();
        flushAndClear();
    }

    @Test
    @Tag("TC-LAB-01-02")
    void aLessonHasOneLabAndAskingForASecondKeepsTheFirst() {
        authoring.create(teacher, courseId, lessonId, new CreateLabCommand(LabMode.PROGRAM));
        flushAndClear();

        assertThatThrownBy(() -> authoring.create(teacher, courseId, lessonId, new CreateLabCommand(LabMode.PROGRAM)))
                .isInstanceOf(AlreadyExistException.class);
        flushAndClear();

        assertThat(labs.findById(lessonId).orElseThrow().getMode()).isEqualTo(LabMode.PROGRAM);
    }

    @Test
    @Tag("TC-LAB-01-02")
    void savingReplacesCasesAndHintsKeepsTheNamedCaseAndDropsTheRest() {
        authoring.create(teacher, courseId, lessonId, new CreateLabCommand(LabMode.PROGRAM));
        flushAndClear();
        authoring.save(teacher, courseId, lessonId, draft("Add two numbers", List.of(
                new SaveLabDraftCommand.TestCase(null, "one", "1 2", "3", true, 1, true),
                new SaveLabDraftCommand.TestCase(null, "two", "2 2", "4", false, 2, true)), List.of("first hint", "second hint")), false);
        flushAndClear();

        LabLesson saved = labs.findById(lessonId).orElseThrow();
        assertThat(saved.getTestCases()).extracting(LabTestCase::getName).containsExactly("one", "two");
        assertThat(saved.getTestCases()).extracting(LabTestCase::getWeight).containsExactly(1, 2);
        assertThat(saved.getHints()).extracting(LabHint::getBody).containsExactly("first hint", "second hint");
        assertThat(saved.getLanguages()).hasSize(1);
        String keptId = saved.getTestCases().get(0).getId();

        authoring.save(teacher, courseId, lessonId, draft("Add two numbers", List.of(
                new SaveLabDraftCommand.TestCase(keptId, "one renamed", "1 2", "3", true, 1, true)), List.of("only hint")), false);
        flushAndClear();

        LabLesson replaced = labs.findById(lessonId).orElseThrow();
        assertThat(replaced.getTestCases()).singleElement().satisfies(test -> {
            assertThat(test.getId()).isEqualTo(keptId);
            assertThat(test.getName()).isEqualTo("one renamed");
        });
        assertThat(replaced.getHints()).extracting(LabHint::getBody).containsExactly("only hint");
    }

    @Test
    @Tag("TC-LAB-01-02")
    void theDraftHashChangesWithTheContentAndNotWithASecondIdenticalSave() {
        authoring.create(teacher, courseId, lessonId, new CreateLabCommand(LabMode.PROGRAM));
        var cases = List.of(new SaveLabDraftCommand.TestCase(null, "one", "1 2", "3", true, 1, true));
        authoring.save(teacher, courseId, lessonId, draft("Statement", cases, List.of()), false);
        flushAndClear();
        String first = labs.findById(lessonId).orElseThrow().getDraftHash();
        String keptId = labs.findById(lessonId).orElseThrow().getTestCases().get(0).getId();
        var sameCases = List.of(new SaveLabDraftCommand.TestCase(keptId, "one", "1 2", "3", true, 1, true));

        authoring.save(teacher, courseId, lessonId, draft("Statement", sameCases, List.of()), false);
        flushAndClear();
        assertThat(labs.findById(lessonId).orElseThrow().getDraftHash()).isEqualTo(first);

        authoring.save(teacher, courseId, lessonId, draft("A different statement", sameCases, List.of()), false);
        flushAndClear();
        assertThat(labs.findById(lessonId).orElseThrow().getDraftHash()).isNotEqualTo(first);
    }

    @Test
    @Tag("TC-LAB-01-02")
    void anInvalidDraftIsRefusedAndTheStoredOneIsUntouched() {
        authoring.create(teacher, courseId, lessonId, new CreateLabCommand(LabMode.PROGRAM));
        authoring.save(teacher, courseId, lessonId, draft("Good statement", List.of(
                new SaveLabDraftCommand.TestCase(null, "one", "1 2", "3", true, 1, true)), List.of()), false);
        flushAndClear();

        var bad = new SaveLabDraftCommand(LabMode.PROGRAM, null, "Bad statement", 1, null, null, null, null, null, null,
                List.of(), List.of(), List.of());
        assertThatThrownBy(() -> authoring.save(teacher, courseId, lessonId, bad, false))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
        flushAndClear();

        LabLesson stored = labs.findById(lessonId).orElseThrow();
        assertThat(stored.getStatement()).isEqualTo("Good statement");
        assertThat(stored.getTestCases()).hasSize(1);
    }

    @Test
    @Tag("TC-LAB-01-02")
    void aRuntimeThePlatformDoesNotRunIsRefused() {
        authoring.create(teacher, courseId, lessonId, new CreateLabCommand(LabMode.PROGRAM));
        flushAndClear();
        var unknown = new SaveLabDraftCommand(LabMode.PROGRAM, null, "s", null, null, null, null, null, null, null,
                List.of(new SaveLabDraftCommand.Language("no-such-runtime", "", false, null)), List.of(), List.of());

        assertThatThrownBy(() -> authoring.save(teacher, courseId, lessonId, unknown, false)).isInstanceOf(BadRequestException.class);
        flushAndClear();

        assertThat(labs.findById(lessonId).orElseThrow().getLanguages()).isEmpty();
    }

    @Test
    @Tag("TC-LAB-01-02")
    void anotherInstructorCannotCreateOrSaveTheLab() {
        authoring.create(teacher, courseId, lessonId, new CreateLabCommand(LabMode.PROGRAM));
        flushAndClear();
        String stranger = "stranger-" + UUID.randomUUID();

        assertThatThrownBy(() -> authoring.save(stranger, courseId, lessonId, draft("Stolen", List.of(), List.of()), false))
                .isInstanceOf(ForbiddenException.class);
        flushAndClear();

        assertThat(labs.findById(lessonId).orElseThrow().getStatement()).isNotEqualTo("Stolen");
    }

    private SaveLabDraftCommand draft(String statement, List<SaveLabDraftCommand.TestCase> cases, List<String> hints) {
        return new SaveLabDraftCommand(LabMode.PROGRAM, null, statement, 10, new BigDecimal("5.00"), 2000, 256, null, null, null,
                List.of(new SaveLabDraftCommand.Language(runtimeId, "", false, null)), cases, hints);
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }
}
