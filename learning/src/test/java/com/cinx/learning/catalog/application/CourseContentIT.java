package com.cinx.learning.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.learning.AbstractMySqlContainerTest;
import com.cinx.learning.catalog.application.command.CreateLessonCommand;
import com.cinx.learning.catalog.application.command.CreateQuizLessonCommand;
import com.cinx.learning.catalog.application.command.CreateQuizOptionCommand;
import com.cinx.learning.catalog.application.command.CreateQuizQuestionCommand;
import com.cinx.learning.catalog.application.command.CreateSectionCommand;
import com.cinx.learning.catalog.application.command.MoveLessonCommand;
import com.cinx.learning.catalog.application.command.MoveSectionCommand;
import com.cinx.learning.catalog.application.command.UpdateLessonCommand;
import com.cinx.learning.catalog.application.command.UpdateQuizOptionCommand;
import com.cinx.learning.catalog.application.command.UpdateQuizQuestionCommand;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseDraft;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.catalog.domain.Lesson;
import com.cinx.learning.catalog.domain.LessonRepository;
import com.cinx.learning.catalog.domain.QuizOption;
import com.cinx.learning.catalog.domain.QuizQuestion;
import com.cinx.learning.catalog.domain.QuizQuestionRepository;
import com.cinx.learning.catalog.domain.ScoringMethod;
import com.cinx.learning.catalog.domain.ScoringMode;
import com.cinx.learning.catalog.domain.Section;
import com.cinx.learning.catalog.domain.SectionRepository;
import com.cinx.learning.shared.domain.CourseStatus;
import com.cinx.learning.shared.domain.LessonType;
import com.cinx.learning.shared.domain.QuizQuestionType;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * Course > section > lesson > quiz question > option, through the real services and MySQL. Every step reads the
 * rows back after a flush and a clear, so a status code or a mocked repository can never stand in for the data.
 */
@Transactional
class CourseContentIT extends AbstractMySqlContainerTest {
    @Autowired CourseRepository courses;
    @Autowired ICourseDraftService drafts;
    @Autowired ISectionService sections;
    @Autowired ILessonService lessons;
    @Autowired IQuizService quizzes;
    @Autowired IQuizQuestionService questions;
    @Autowired SectionRepository sectionRepository;
    @Autowired LessonRepository lessonRepository;
    @Autowired QuizQuestionRepository questionRepository;
    @Autowired EntityManager em;

    private String teacher;
    private String courseId;
    private String draftId;

    @BeforeEach
    void aDraftCourse() {
        teacher = "teacher-" + UUID.randomUUID();
        Course course = new Course();
        course.setTitle("content-" + UUID.randomUUID());
        course.setDescription("content");
        course.setStatus(CourseStatus.DRAFT);
        course.setPrice(new BigDecimal("100000"));
        course.setDuration(30L);
        course.setHasCertificate(false);
        course.setInstructorId(teacher);
        course = courses.save(course);
        courseId = course.getId();
        CourseDraft draft = drafts.getOrCreateDraft(course);
        draftId = draft.getId();
        flushAndClear();
    }

    @Test
    @Tag("TC-STU-01-03")
    void sectionsKeepTheirOrderWhenOneIsMovedAndNothingIsDuplicated() {
        String a = section("A");
        String b = section("B");
        String c = section("C");
        assertThat(sectionTitles()).containsExactly("A", "B", "C");

        sections.moveSection(teacher, courseId, c, new MoveSectionCommand(null, a));
        flushAndClear();
        assertThat(sectionTitles()).containsExactly("C", "A", "B");

        sections.moveSection(teacher, courseId, c, new MoveSectionCommand(b, null));
        flushAndClear();
        assertThat(sectionTitles()).containsExactly("A", "B", "C");
        assertThat(sectionRepository.findDraftByDraft(draftId)).hasSize(3);
    }

    @Test
    @Tag("TC-STU-01-03")
    void movingASectionNextToAStrangerIsRefusedAndTheOrderStays() {
        String a = section("A");
        String b = section("B");

        assertThatThrownBy(() -> sections.moveSection(teacher, courseId, a, new MoveSectionCommand("no-such-section", null)))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.LESSON_ORDER_INVALID);
        assertThatThrownBy(() -> sections.moveSection(teacher, courseId, a, new MoveSectionCommand(a, b)))
                .isInstanceOf(BadRequestException.class);
        flushAndClear();

        assertThat(sectionTitles()).containsExactly("A", "B");
    }

    @Test
    @Tag("TC-STU-01-03")
    void deletingASectionRemovesItsLessonsAndKeepsTheSiblings() {
        String keep = section("keep");
        String drop = section("drop");
        lesson(keep, "keep-1", LessonType.ARTICLE);
        lesson(drop, "drop-1", LessonType.VIDEO);
        lesson(drop, "drop-2", LessonType.ASSIGNMENT);
        assertThat(allLessonTitles()).containsExactlyInAnyOrder("keep-1", "drop-1", "drop-2");

        sections.deleteSection(teacher, courseId, drop);
        flushAndClear();

        assertThat(sectionTitles()).containsExactly("keep");
        assertThat(allLessonTitles()).containsExactly("keep-1");
    }

    @Test
    @Tag("TC-STU-01-03")
    void everyLessonTypeIsStoredOnceAndReadsBackInTheOrderItWasAdded() {
        String section = section("S");
        LessonType[] types = LessonType.values();
        for (LessonType type : types) {
            lesson(section, type.name().toLowerCase(), type);
        }
        flushAndClear();

        List<Lesson> stored = lessonsOf(section);
        assertThat(stored).extracting(Lesson::getLessonType).containsExactly(types);
        assertThat(stored).extracting(Lesson::getTitle)
                .containsExactly("video", "article", "quiz", "assignment", "lab");
        assertThat(stored).extracting(Lesson::getOrderIndex).isSorted().doesNotHaveDuplicates();
    }

    @Test
    @Tag("TC-STU-01-03")
    void aLessonMovesToAnotherSectionAndLeavesNothingBehind() {
        String first = section("first");
        String second = section("second");
        String l1 = lesson(first, "l1", LessonType.ARTICLE);
        String l2 = lesson(first, "l2", LessonType.ARTICLE);
        String l3 = lesson(second, "l3", LessonType.ARTICLE);

        lessons.moveLesson(teacher, courseId, l1, new MoveLessonCommand(second, l3, null));
        flushAndClear();

        assertThat(titles(lessonsOf(first))).containsExactly("l2");
        assertThat(titles(lessonsOf(second))).containsExactly("l3", "l1");
        assertThat(allLessonTitles()).hasSize(3);

        lessons.moveLesson(teacher, courseId, l2, new MoveLessonCommand(second, null, l3));
        flushAndClear();

        assertThat(lessonsOf(first)).isEmpty();
        assertThat(titles(lessonsOf(second))).containsExactly("l2", "l3", "l1");
    }

    @Test
    @Tag("TC-STU-01-03")
    void deletingALessonRemovesOnlyThatRow() {
        String section = section("S");
        String one = lesson(section, "one", LessonType.ARTICLE);
        lesson(section, "two", LessonType.VIDEO);
        lesson(section, "three", LessonType.LAB);

        lessons.deleteLesson(teacher, courseId, section, one);
        flushAndClear();

        assertThat(titles(lessonsOf(section))).containsExactly("two", "three");
    }

    @Test
    @Tag("TC-STU-01-03")
    void onlyAnArticleOrAVideoCanBeAPreview() {
        String section = section("S");

        assertThatThrownBy(() -> lessons.createLesson(teacher, courseId, section,
                new CreateLessonCommand("quiz-preview", 5L, LessonType.QUIZ, true, null, false)))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.LESSON_TYPE_INVALID);
        lessons.createLesson(teacher, courseId, section,
                new CreateLessonCommand("video-preview", 5L, LessonType.VIDEO, true, null, false));
        flushAndClear();

        assertThat(titles(lessonsOf(section))).containsExactly("video-preview");
        assertThat(lessonsOf(section).get(0).getIsPreview()).isTrue();
    }

    @Test
    @Tag("TC-STU-01-03")
    void prerequisitesAreStoredAndACycleIsRefusedWithoutChangingThem() {
        String section = section("S");
        String a = lesson(section, "a", LessonType.ARTICLE);
        String b = lessons.createLesson(teacher, courseId, section,
                new CreateLessonCommand("b", 5L, LessonType.ARTICLE, false, List.of(a, a), false)).id();
        flushAndClear();
        assertThat(byTitle(section, "b").getPrerequisiteIds()).containsExactly(a);

        assertThatThrownBy(() -> lessons.updateLesson(teacher, courseId, section, a,
                new UpdateLessonCommand(null, null, null, List.of(b))))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.LESSON_PREREQUISITE_CYCLE);
        assertThatThrownBy(() -> lessons.updateLesson(teacher, courseId, section, a,
                new UpdateLessonCommand(null, null, null, List.of(a))))
                .isInstanceOf(BadRequestException.class);
        flushAndClear();

        assertThat(byTitle(section, "a").getPrerequisiteIds()).isEmpty();
        assertThat(byTitle(section, "b").getPrerequisiteIds()).containsExactly(a);
    }

    @Test
    @Tag("TC-STU-06-01")
    void aQuizStoresItsQuestionsAndOptionsExactlyOnce() {
        String quiz = quizLesson();
        quizzes.createQuiz(teacher, courseId, quiz, quizSettings(1,
                choice("Pick one", QuizQuestionType.SINGLE_CHOICE, "a", "b", "c"),
                choice("Pick some", QuizQuestionType.MULTI_CHOICE, "x", "y"),
                new CreateQuizQuestionCommand("Explain", QuizQuestionType.ESSAY, ScoringMethod.ALL_OR_NOTHING,
                        List.of(), "model answer", null, false)));
        flushAndClear();

        List<QuizQuestion> stored = questionRepository.findAllByQuizLessonId(quiz);
        assertThat(stored).extracting(QuizQuestion::getQuestionText).containsExactlyInAnyOrder("Pick one", "Pick some", "Explain");
        assertThat(optionTexts(stored, "Pick one")).containsExactly("a", "b", "c");
        assertThat(optionTexts(stored, "Pick some")).containsExactly("x", "y");
        assertThat(optionTexts(stored, "Explain")).isEmpty();
        assertThat(optionsOf(stored, "Pick one")).filteredOn(QuizOption::getIsCorrect).hasSize(1);
    }

    @Test
    @Tag("TC-STU-06-01")
    void creatingTheSameQuizTwiceIsRefusedAndKeepsTheFirstQuestions() {
        String quiz = quizLesson();
        quizzes.createQuiz(teacher, courseId, quiz, quizSettings(1, choice("Only", QuizQuestionType.SINGLE_CHOICE, "a", "b")));
        flushAndClear();

        assertThatThrownBy(() -> quizzes.createQuiz(teacher, courseId, quiz,
                quizSettings(1, choice("Other", QuizQuestionType.SINGLE_CHOICE, "c", "d"))))
                .isInstanceOf(RuntimeException.class);
        flushAndClear();

        assertThat(questionRepository.findAllByQuizLessonId(quiz)).extracting(QuizQuestion::getQuestionText)
                .containsExactly("Only");
    }

    @Test
    @Tag("TC-STU-06-01")
    void replacingAQuestionsOptionsLeavesTheOldRowsGoneAndTheNewOnesOnce() {
        String quiz = quizLesson();
        quizzes.createQuiz(teacher, courseId, quiz, quizSettings(1, choice("Q", QuizQuestionType.SINGLE_CHOICE, "a", "b", "c")));
        flushAndClear();
        QuizQuestion question = questionRepository.findAllByQuizLessonId(quiz).get(0);
        QuizOption keepB = optionsOf(List.of(question), "Q").stream()
                .filter(o -> o.getOptionText().equals("b")).findFirst().orElseThrow();

        questions.updateQuestion(teacher, courseId, quiz, question.getId(), new UpdateQuizQuestionCommand(
                "Q edited", ScoringMethod.ALL_OR_NOTHING,
                List.of(new UpdateQuizOptionCommand(keepB.getId(), "b edited", true, 1, null),
                        new UpdateQuizOptionCommand(null, "d", false, 2, null)),
                null, "because"));
        flushAndClear();

        List<QuizQuestion> stored = questionRepository.findAllByQuizLessonId(quiz);
        assertThat(stored).hasSize(1);
        assertThat(stored.get(0).getQuestionText()).isEqualTo("Q edited");
        assertThat(stored.get(0).getExplanation()).isEqualTo("because");
        assertThat(stored.get(0).getOptions()).extracting(QuizOption::getOptionText)
                .containsExactlyInAnyOrder("b edited", "d");
        assertThat(stored.get(0).getOptions()).extracting(QuizOption::getId).contains(keepB.getId());
    }

    @Test
    @Tag("TC-STU-06-01")
    void deletingAQuestionRemovesItsOptionsAndKeepsTheOthers() {
        String quiz = quizLesson();
        quizzes.createQuiz(teacher, courseId, quiz, quizSettings(1,
                choice("one", QuizQuestionType.SINGLE_CHOICE, "a", "b"),
                choice("two", QuizQuestionType.SINGLE_CHOICE, "c", "d")));
        flushAndClear();
        QuizQuestion one = byText(quiz, "one");

        questions.deleteQuestion(teacher, courseId, quiz, one.getId());
        flushAndClear();

        List<QuizQuestion> stored = questionRepository.findAllByQuizLessonId(quiz);
        assertThat(stored).extracting(QuizQuestion::getQuestionText).containsExactly("two");
        assertThat(optionTexts(stored, "two")).containsExactly("c", "d");
        assertThat(em.createQuery("select count(o) from QuizOption o where o.quizQuestion.id = :id", Long.class)
                .setParameter("id", one.getId()).getSingleResult()).isZero();
    }

    @Test
    @Tag("TC-STU-06-01")
    void aQuizCannotGoBelowItsQuestionsPerSessionAndKeepsEveryQuestion() {
        String quiz = quizLesson();
        quizzes.createQuiz(teacher, courseId, quiz, quizSettings(2,
                choice("one", QuizQuestionType.SINGLE_CHOICE, "a", "b"),
                choice("two", QuizQuestionType.SINGLE_CHOICE, "c", "d")));
        flushAndClear();

        assertThatThrownBy(() -> questions.deleteQuestion(teacher, courseId, quiz, byText(quiz, "one").getId()))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.QUIZ_CONFIGURATION_INVALID);
        flushAndClear();

        assertThat(questionRepository.findAllByQuizLessonId(quiz)).hasSize(2);
        assertThat(optionTexts(questionRepository.findAllByQuizLessonId(quiz), "one")).containsExactly("a", "b");
    }

    private String section(String title) {
        return sections.createSection(teacher, courseId, new CreateSectionCommand(title, null, 10L, false)).id();
    }

    private String lesson(String sectionId, String title, LessonType type) {
        String id = lessons.createLesson(teacher, courseId, sectionId,
                new CreateLessonCommand(title, 5L, type, false, null, false)).id();
        flushAndClear();
        return id;
    }

    private String quizLesson() {
        return lesson(section("quiz-section"), "quiz", LessonType.QUIZ);
    }

    private List<String> sectionTitles() {
        return sectionRepository.findDraftByDraft(draftId).stream()
                .sorted(Comparator.comparing(Section::getOrderIndex)).map(Section::getTitle).toList();
    }

    private List<Lesson> lessonsOf(String sectionStableId) {
        String sectionRowId = sectionRepository.findDraftSection(draftId, sectionStableId).orElseThrow().getId();
        return lessonRepository.findDraftByDraft(draftId).stream()
                .filter(l -> sectionRowId.equals(l.getSectionId()))
                .sorted(Comparator.comparing(Lesson::getOrderIndex)).toList();
    }

    private Lesson byTitle(String sectionStableId, String title) {
        return lessonsOf(sectionStableId).stream().filter(l -> title.equals(l.getTitle())).findFirst().orElseThrow();
    }

    private List<String> allLessonTitles() {
        return titles(lessonRepository.findDraftByDraft(draftId));
    }

    private static List<String> titles(List<Lesson> list) {
        return list.stream().map(Lesson::getTitle).toList();
    }

    private QuizQuestion byText(String quizLessonId, String text) {
        return questionRepository.findAllByQuizLessonId(quizLessonId).stream()
                .filter(q -> text.equals(q.getQuestionText())).findFirst().orElseThrow();
    }

    private static List<QuizOption> optionsOf(List<QuizQuestion> stored, String text) {
        return stored.stream().filter(q -> text.equals(q.getQuestionText())).findFirst().orElseThrow()
                .getOptions().stream().sorted(Comparator.comparing(QuizOption::getOptionOrder)).toList();
    }

    private static List<String> optionTexts(List<QuizQuestion> stored, String text) {
        return optionsOf(stored, text).stream().map(QuizOption::getOptionText).toList();
    }

    private static CreateQuizQuestionCommand choice(String text, QuizQuestionType type, String... options) {
        List<CreateQuizOptionCommand> list = new java.util.ArrayList<>();
        for (int i = 0; i < options.length; i++) {
            list.add(new CreateQuizOptionCommand(options[i], i == 0, i + 1, null));
        }
        return new CreateQuizQuestionCommand(text, type, ScoringMethod.ALL_OR_NOTHING, list, null, null, false);
    }

    private static CreateQuizLessonCommand quizSettings(int perSession, CreateQuizQuestionCommand... qs) {
        CreateQuizLessonCommand command = new CreateQuizLessonCommand();
        command.setNumberOfQuestionPerQuizSession(perSession);
        command.setScoringMode(ScoringMode.HIGHEST);
        command.setQuestions(List.of(qs));
        return command;
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }
}
