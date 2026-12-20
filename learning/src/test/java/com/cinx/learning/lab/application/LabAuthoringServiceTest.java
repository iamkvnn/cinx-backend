package com.cinx.learning.lab.application;

import com.cinx.common.exception.AlreadyExistException;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.FieldValidationError;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.lab.application.command.CreateLabCommand;
import com.cinx.learning.lab.application.command.SaveLabDraftCommand;
import com.cinx.learning.lab.application.mapper.LabDraftViewMapper;
import com.cinx.learning.lab.application.query.LabDraftView;
import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabSignature;
import com.cinx.learning.lab.domain.LabTestCase;
import com.cinx.learning.shared.domain.LessonType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LabAuthoringServiceTest {
    private static final String USER = "instructor-1";
    private static final String COURSE = "course-1";
    // the lesson's stable id, distinct from any row id
    private static final String LESSON = "lesson-stable-7";
    private static final LabSignature TOP_BOOKS = new LabSignature("topBooks",
            List.of(new LabSignature.Param("codes", "string[]"), new LabSignature.Param("k", "int")), "string[]");

    private final ILessonService lessons = mock(ILessonService.class);
    private final LabLessonRepository labs = mock(LabLessonRepository.class);
    private final LabRuntimeCatalog catalog = new LabRuntimeCatalog();
    private final LabDraftViewMapper views = Mappers.getMapper(LabDraftViewMapper.class);
    private final LabReleaseService releases = mock(LabReleaseService.class);
    private LabAuthoringService service;

    @BeforeEach
    void setUp() {
        service = new LabAuthoringService(lessons, labs, catalog, new LabDraftValidator(catalog), views, releases);
        when(labs.save(any())).thenAnswer(call -> call.getArgument(0));
    }

    private static LabLesson stored() {
        return LabLesson.builder()
                .lessonId(LESSON)
                .signature(TOP_BOOKS)
                .testCases(new ArrayList<>(List.of(
                        LabTestCase.builder().id("case-a").position(0).input("[\"B2\",\"B1\",\"B2\"]\n1").expected("[\"B2\"]").visible(true).build(),
                        LabTestCase.builder().id("case-b").position(1).input("[\"B1\"]\n1").expected("[\"B1\"]").build())))
                .build();
    }

    private static SaveLabDraftCommand draft(LabMode mode, LabSignature signature, List<SaveLabDraftCommand.Language> languages,
                                             List<SaveLabDraftCommand.TestCase> cases) {
        return new SaveLabDraftCommand(mode, signature, "Đề bài", 30, new BigDecimal("7.5"), 2000, 256, LabComparator.TOKENS,
                null, null, languages, cases, List.of("Đếm trước", " "));
    }

    @Test
    void readingADraftChecksTheCallerEditsTheLabLesson() {
        doThrow(new NotFoundException("Lesson not found")).when(lessons).ensureLessonInstructor(USER, COURSE, LESSON, LessonType.LAB);

        assertThatThrownBy(() -> service.get(USER, COURSE, LESSON)).isInstanceOf(NotFoundException.class);
        verify(labs, never()).findById(any());
    }

    @Test
    void readingALessonWithoutALabIsNotFound() {
        when(labs.findById(LESSON)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(USER, COURSE, LESSON)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void createStartsAnEmptyFunctionDraftOnce() {
        when(labs.findById(LESSON)).thenReturn(Optional.empty());

        LabDraftView view = service.create(USER, COURSE, LESSON, new CreateLabCommand(null)).draft();

        assertThat(view.mode()).isEqualTo(LabMode.FUNCTION);
        assertThat(view.comparator()).isEqualTo(LabComparator.VALUE);
        assertThat(view.passScore()).isEqualByComparingTo("5");
        assertThat(view.contentHash()).hasSize(64);
        verify(lessons).ensureLessonInstructor(USER, COURSE, LESSON, LessonType.LAB);

        when(labs.findById(LESSON)).thenReturn(Optional.of(stored()));
        assertThatThrownBy(() -> service.create(USER, COURSE, LESSON, new CreateLabCommand(LabMode.PROGRAM)))
                .isInstanceOf(AlreadyExistException.class);
    }

    @Test
    void saveGeneratesFunctionStartersUnlessEditedAndForcesTheValueComparator() {
        when(labs.findById(LESSON)).thenReturn(Optional.of(stored()));

        LabDraftView view = service.save(USER, COURSE, LESSON, draft(LabMode.FUNCTION, TOP_BOOKS, List.of(
                new SaveLabDraftCommand.Language("python-3.12", "stale", false, "class Solution: ..."),
                new SaveLabDraftCommand.Language("java-21", "// mine", true, null)), List.of()), false).draft();

        assertThat(view.comparator()).isEqualTo(LabComparator.VALUE);
        assertThat(view.languages().get(0).starterCode()).startsWith("class Solution:\n    def topBooks(self, codes: List[str], k: int)");
        assertThat(view.languages().get(1).starterCode()).isEqualTo("// mine");
        assertThat(view.referenceRuntimeId()).isEqualTo("python-3.12");
        assertThat(view.passScore()).isEqualByComparingTo("7.50");
        assertThat(view.hints()).containsExactly("Đếm trước");
    }

    @Test
    void saveKeepsCaseIdsOfThisLabOnlyAndExpectedOnlyWhileTheInputHolds() {
        when(labs.findById(LESSON)).thenReturn(Optional.of(stored()));

        LabDraftView view = service.save(USER, COURSE, LESSON, draft(LabMode.FUNCTION, TOP_BOOKS, List.of(), List.of(
                new SaveLabDraftCommand.TestCase("case-a", null, "[\"B2\",\"B1\",\"B2\"]\n1", "ignored", true, 2, false),
                new SaveLabDraftCommand.TestCase("case-b", "  Hoà  ", "[\"B1\",\"B1\"]\n1", null, false, null, false),
                new SaveLabDraftCommand.TestCase("other-labs-case", null, "[]\n1", "[]", false, 1, true))), false).draft();

        assertThat(view.cases()).extracting(LabDraftView.TestCase::id).startsWith("case-a", "case-b").doesNotContain("other-labs-case");
        assertThat(view.cases().get(0).expected()).isEqualTo("[\"B2\"]");
        assertThat(view.cases().get(0).weight()).isEqualTo(2);
        assertThat(view.cases().get(1).expected()).isNull();
        assertThat(view.cases().get(1).name()).isEqualTo("Hoà");
        assertThat(view.cases().get(2).expected()).isEqualTo("[]");
        assertThat(view.cases()).extracting(LabDraftView.TestCase::id).doesNotHaveDuplicates();
    }

    @Test
    void changingTheSignatureDropsTheFilledExpectedOutputs() {
        when(labs.findById(LESSON)).thenReturn(Optional.of(stored()));
        LabSignature longer = new LabSignature("topBooks",
                List.of(new LabSignature.Param("codes", "string[]"), new LabSignature.Param("k", "long")), "string[]");

        LabDraftView view = service.save(USER, COURSE, LESSON, draft(LabMode.FUNCTION, longer, List.of(), List.of(
                new SaveLabDraftCommand.TestCase("case-a", null, "[\"B2\",\"B1\",\"B2\"]\n1", null, true, 1, false))), false).draft();

        assertThat(view.cases().get(0).expected()).isNull();
    }

    @Test
    @Tag("TC-LAB-01-02")
    void aTypedOutputOfALockedCaseIsSavedAsTypedNotRefilledFromTheStoredValue() {
        when(labs.findById(LESSON)).thenReturn(Optional.of(stored()));

        LabDraftView view = service.save(USER, COURSE, LESSON, draft(LabMode.FUNCTION, TOP_BOOKS, List.of(), List.of(
                new SaveLabDraftCommand.TestCase("case-a", null, "[\"B2\",\"B1\",\"B2\"]\n1", "[\"B9\"]", true, 2, true))), false).draft();

        assertThat(view.cases()).singleElement().satisfies(c -> {
            assertThat(c.expected()).isEqualTo("[\"B9\"]");
            assertThat(c.expectedLocked()).isTrue();
        });
    }

    @Test
    @Tag("TC-LAB-01-03")
    void programModeDerivesTheStarterFromTheMarkedSolutionAndDropsTheSignature() {
        when(labs.findById(LESSON)).thenReturn(Optional.of(stored()));

        LabDraftView view = service.save(USER, COURSE, LESSON, draft(LabMode.PROGRAM, TOP_BOOKS, List.of(
                new SaveLabDraftCommand.Language("python-3.12", null, false, "n = int(input())\n# BEGIN SOLUTION\nprint(n)\n# END SOLUTION")),
                List.of(new SaveLabDraftCommand.TestCase(null, null, "3\n", null, true, 1, false))), false).draft();

        assertThat(view.signature()).isNull();
        assertThat(view.comparator()).isEqualTo(LabComparator.TOKENS);
        assertThat(view.languages().get(0).starterCode()).isEqualTo("n = int(input())\npass  # TODO: viết phần này");
    }

    @Test
    void savingWithTheCheckStartsItOnTheSavedContent() {
        when(labs.findById(LESSON)).thenReturn(Optional.of(stored()));

        service.save(USER, COURSE, LESSON, draft(LabMode.FUNCTION, TOP_BOOKS, List.of(), List.of()), true);

        verify(releases).startCheck(argThat(lab -> lab.getStatement().equals("Đề bài")), eq(USER));
    }

    @Test
    void theContentHashFollowsTheContent() {
        when(labs.findById(LESSON)).thenReturn(Optional.of(stored()));
        SaveLabDraftCommand one = draft(LabMode.FUNCTION, TOP_BOOKS, List.of(), List.of());

        String first = service.save(USER, COURSE, LESSON, one, false).draft().contentHash();
        String again = service.save(USER, COURSE, LESSON, one, false).draft().contentHash();
        String changed = service.save(USER, COURSE, LESSON, new SaveLabDraftCommand(LabMode.FUNCTION, TOP_BOOKS, "Đề khác", 30,
                new BigDecimal("7.5"), 2000, 256, null, null, null, List.of(), List.of(), List.of()), false).draft().contentHash();

        assertThat(again).isEqualTo(first);
        assertThat(changed).isNotEqualTo(first);
    }

    @Test
    void anInvalidDraftIsRejectedWithEveryProblemNamed() {
        when(labs.findById(LESSON)).thenReturn(Optional.of(stored()));
        SaveLabDraftCommand bad = new SaveLabDraftCommand(LabMode.FUNCTION,
                new LabSignature("top books", List.of(new LabSignature.Param("k", "int"), new LabSignature.Param("k", "float")), "int"),
                "x", 1, new BigDecimal("10.5"), 100, 256, null, 0, "java-21",
                List.of(new SaveLabDraftCommand.Language("postgres-16", null, false, null),
                        new SaveLabDraftCommand.Language("ruby-3", null, false, null)),
                List.of(new SaveLabDraftCommand.TestCase(null, null, "1", null, true, 11, true)),
                List.of());

        assertThatThrownBy(() -> service.save(USER, COURSE, LESSON, bad, false))
                .isInstanceOfSatisfying(BadRequestException.class, e -> {
                    @SuppressWarnings("unchecked")
                    List<FieldValidationError> errors = (List<FieldValidationError>) e.getProperties().get("errors");
                    assertThat(errors).extracting(FieldValidationError::field).contains(
                            "estimatedMinutes", "passScore", "timeLimitMs", "maxSubmissions",
                            "signature.functionName", "signature.params[1].name", "signature.params[1].type",
                            "languages[0].runtimeId", "languages[1].runtimeId", "referenceRuntimeId",
                            "cases[0].weight", "cases[0].expected");
                });
        verify(labs, never()).save(any());
    }

    @Test
    void aTestInputMustFitTheSignature() {
        when(labs.findById(LESSON)).thenReturn(Optional.of(stored()));

        assertThatThrownBy(() -> service.save(USER, COURSE, LESSON, draft(LabMode.FUNCTION, TOP_BOOKS, List.of(), List.of(
                new SaveLabDraftCommand.TestCase(null, null, "[\"B1\"]\n\"2\"", "[1]", true, 1, true))), false))
                .isInstanceOfSatisfying(BadRequestException.class, e -> {
                    @SuppressWarnings("unchecked")
                    List<FieldValidationError> errors = (List<FieldValidationError>) e.getProperties().get("errors");
                    assertThat(errors).extracting(FieldValidationError::message)
                            .containsExactly("line 2 (k): needs an int", "elements must be string");
                });
    }
}
