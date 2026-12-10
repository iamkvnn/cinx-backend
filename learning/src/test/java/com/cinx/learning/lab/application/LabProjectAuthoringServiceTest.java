package com.cinx.learning.lab.application;

import com.cinx.common.exception.AlreadyExistException;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.FieldValidationError;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.lab.application.command.SaveLabProjectCommand;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.query.LabProjectAuthoringView;
import com.cinx.learning.lab.application.query.LabProjectDraftView;
import com.cinx.learning.lab.application.query.LabStackView;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabGradingMode;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.shared.domain.LessonType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class LabProjectAuthoringServiceTest {
    private static final String USER = "instructor-1";
    private static final String COURSE = "course-1";
    private static final String LESSON = "lesson-stable-7";

    private final ILessonService lessons = mock(ILessonService.class);
    private final LabFakes.Labs labs = new LabFakes.Labs();
    private final LabFakes.Releases releases = new LabFakes.Releases();
    private final LabFakes.Attempts attempts = new LabFakes.Attempts();
    private final List<LabRunRequested> queued = new ArrayList<>();
    private final LabStackCatalog catalog = new LabStackCatalog();
    private LabProjectAuthoringService service;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-15T08:00:00Z"), ZoneOffset.UTC);
        var releaseService = new LabReleaseService(lessons, labs, releases, attempts, new LabRuntimeCatalog(), queued::add, mock(LabRootAccess.class), new ObjectMapper(), clock);
        service = new LabProjectAuthoringService(lessons, labs, catalog, new LabProjectValidator(catalog), releaseService);
    }

    private static SaveLabProjectCommand.File file(String path, LabFileRole role, String solution) {
        return new SaveLabProjectCommand.File(path, role, solution, null, false);
    }

    private static SaveLabProjectCommand save(SaveLabProjectCommand.File... files) {
        return new SaveLabProjectCommand(null, "Đề bài", 30, new BigDecimal("7.5"), 3, 60, 512, List.of("Gợi ý", " "), List.of(files));
    }

    private static SaveLabProjectCommand.File editable() {
        return file("src/books.js", LabFileRole.EDITABLE, "export const f = () => {\n  // BEGIN SOLUTION\n  return 1;\n  // END SOLUTION\n};\n");
    }

    private static SaveLabProjectCommand.File test() {
        return file("tests/books.test.js", LabFileRole.VISIBLE_TEST, "test source");
    }

    private List<FieldValidationError> errorsOf(SaveLabProjectCommand command) {
        if (labs.rows.isEmpty()) {
            service.create(USER, COURSE, LESSON, "node-api");
        }
        try {
            service.save(USER, COURSE, LESSON, command, false, null);
        } catch (BadRequestException e) {
            assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
            @SuppressWarnings("unchecked")
            List<FieldValidationError> errors = (List<FieldValidationError>) e.getProperties().get("errors");
            return errors;
        }
        return List.of();
    }

    @Test
    void theCatalogListsTheStacksWithDerivedStartersInTheirTemplates() {
        List<LabStackView> stacks = service.stacks();

        assertThat(stacks).hasSize(8);
        LabStackView web = stacks.getFirst();
        assertThat(web.id()).isEqualTo("web-static");
        assertThat(web.template()).filteredOn(f -> f.path().equals("main.js")).singleElement().satisfies(f -> {
            assertThat(f.role()).isEqualTo(LabFileRole.EDITABLE);
            assertThat(f.solution()).contains("return `Xin chào");
            assertThat(f.starter()).contains("TODO").doesNotContain("return `Xin chào");
        });
        assertThat(web.template()).filteredOn(f -> f.role() == LabFileRole.STACK).allSatisfy(f -> assertThat(f.starter()).isNull());
    }

    @Test
    void createSeedsTheDraftFromTheStacksTemplateOnce() {
        LabProjectAuthoringView view = service.create(USER, COURSE, LESSON, "web-static");

        verify(lessons).ensureLessonInstructor(USER, COURSE, LESSON, LessonType.LAB);
        LabProjectDraftView draft = view.draft();
        assertThat(draft.kind()).isEqualTo(LabKind.PROJECT);
        assertThat(draft.stackId()).isEqualTo("web-static");
        assertThat(draft.timeLimitSec()).isEqualTo(120);
        assertThat(draft.memoryLimitMb()).isEqualTo(1024);
        assertThat(draft.draftHash()).hasSize(64);
        assertThat(draft.files()).extracting(LabProjectDraftView.File::path).contains("package.json", "main.js", "tests/main.test.js");
        assertThat(labs.rows.get(LESSON).getGradingMode()).isEqualTo(LabGradingMode.TESTS);
        assertThat(view.validation()).isNull();
        assertThatThrownBy(() -> service.create(USER, COURSE, LESSON, "web-static")).isInstanceOf(AlreadyExistException.class);
    }

    @Test
    void anUnknownStackIsRefused() {
        assertThatThrownBy(() -> service.create(USER, COURSE, LESSON, "cobol")).isInstanceOf(BadRequestException.class);
        assertThat(labs.rows).isEmpty();
    }

    @Test
    void saveRestoresTheStackFilesAndDerivesTheStarterUnlessEdited() {
        service.create(USER, COURSE, LESSON, "node-api");
        String template = catalog.find("node-api").orElseThrow().template().stream().filter(t -> t.path().equals("package.json")).findFirst().orElseThrow().content();

        LabProjectDraftView draft = service.save(USER, COURSE, LESSON, save(
                file("package.json", LabFileRole.STACK, "{\"hacked\":true}"), editable(), test(),
                new SaveLabProjectCommand.File("src/other.js", LabFileRole.EDITABLE, "solution", "my own starter", true)), false, null).draft();

        assertThat(draft.files()).extracting(LabProjectDraftView.File::path).startsWith("package.json", "vitest.config.js");
        assertThat(draft.files().getFirst().solution()).isEqualTo(template);
        assertThat(draft.files().getFirst().role()).isEqualTo(LabFileRole.STACK);
        assertThat(draft.files()).filteredOn(f -> f.path().equals("src/books.js")).singleElement().satisfies(f -> {
            assertThat(f.starter()).isEqualTo("export const f = () => {\n  // TODO: viết phần này\n};\n");
            assertThat(f.starterEdited()).isFalse();
        });
        assertThat(draft.files()).filteredOn(f -> f.path().equals("src/other.js")).singleElement().satisfies(f -> {
            assertThat(f.starter()).isEqualTo("my own starter");
            assertThat(f.starterEdited()).isTrue();
        });
        assertThat(draft.files()).filteredOn(f -> f.role() == LabFileRole.VISIBLE_TEST).singleElement().satisfies(f -> assertThat(f.starter()).isNull());
        assertThat(draft.passScore()).isEqualByComparingTo("7.50");
        assertThat(draft.timeLimitSec()).isEqualTo(60);
        assertThat(draft.hints()).containsExactly("Gợi ý");
    }

    @Test
    void aNewFilesRoleDefaultsFromItsPath() {
        service.create(USER, COURSE, LESSON, "node-api");

        LabProjectDraftView draft = service.save(USER, COURSE, LESSON, save(editable(), test(),
                new SaveLabProjectCommand.File("tests/hidden/x.test.js", null, "hidden", null, false)), false, null).draft();

        assertThat(draft.files()).filteredOn(f -> f.path().equals("tests/hidden/x.test.js")).singleElement()
                .satisfies(f -> assertThat(f.role()).isEqualTo(LabFileRole.HIDDEN_TEST));
    }

    @Test
    void theDraftHashCoversTheWholeTreeAndTheSettings() {
        service.create(USER, COURSE, LESSON, "node-api");
        String a = service.save(USER, COURSE, LESSON, save(editable(), test()), false, null).draft().draftHash();
        String same = service.save(USER, COURSE, LESSON, save(editable(), test()), false, null).draft().draftHash();
        String otherFile = service.save(USER, COURSE, LESSON, save(editable(), file("tests/books.test.js", LabFileRole.VISIBLE_TEST, "edited")), false, null)
                .draft().draftHash();
        String otherSetting = service.save(USER, COURSE, LESSON, new SaveLabProjectCommand(null, "Đề bài", 31, new BigDecimal("7.5"), 3, 60, 512,
                List.of(), List.of(editable(), file("tests/books.test.js", LabFileRole.VISIBLE_TEST, "edited"))), false, null).draft().draftHash();

        assertThat(same).isEqualTo(a);
        assertThat(otherFile).isNotEqualTo(a);
        assertThat(otherSetting).isNotEqualTo(otherFile);
    }

    @Test
    void pathsMustBeRelativeUniqueAndShort() {
        List<FieldValidationError> errors = errorsOf(save(editable(), test(), file("../escape.js", LabFileRole.EDITABLE, "x"),
                file("/abs.js", LabFileRole.EDITABLE, "x"), file("src/books.js", LabFileRole.EDITABLE, "dup"),
                file("a/" + "x".repeat(400) + ".js", LabFileRole.EDITABLE, "x")));

        assertThat(errors).extracting(FieldValidationError::field).contains("files[2].path", "files[3].path", "files[4].path", "files[5].path");
    }

    @Test
    void aFileCannotBeAFolderOfAnother() {
        List<FieldValidationError> errors = errorsOf(save(editable(), test(), file("src", LabFileRole.EDITABLE, "x")));

        assertThat(errors).anyMatch(e -> e.message().contains("folder"));
    }

    @Test
    void anIncompleteDraftSavesAndTheCheckReportsWhatIsMissingWithoutRunningAnything() {
        service.create(USER, COURSE, LESSON, "node-api");

        LabProjectAuthoringView noTest = service.save(USER, COURSE, LESSON, save(editable()), true, null);
        assertThat(noTest.validation().issues()).extracting(i -> i.code().name()).containsExactly("NO_TESTS");

        LabProjectAuthoringView nothing = service.save(USER, COURSE, LESSON, save(), true, null);
        assertThat(nothing.draft().files()).extracting(LabProjectDraftView.File::role).containsOnly(LabFileRole.STACK);
        assertThat(nothing.validation().status().name()).isEqualTo("FAILED");
        assertThat(nothing.validation().issues()).extracting(i -> i.code().name()).containsExactly("NO_TESTS", "NO_EDITABLE_FILE");

        assertThat(service.save(USER, COURSE, LESSON, save(test()), true, null).validation().issues())
                .extracting(i -> i.code().name()).containsExactly("NO_EDITABLE_FILE");
        assertThat(queued).isEmpty();
    }

    @Test
    void sizesAreHeldToTheCatalogLimits() {
        String big = "x".repeat(262_145);

        assertThat(errorsOf(save(editable(), test(), file("src/big.js", LabFileRole.EDITABLE, big))))
                .extracting(FieldValidationError::field).contains("files[2].solution");
    }

    @Test
    void theStackRoleBelongsToTheStacksFilesOnly() {
        assertThat(errorsOf(save(editable(), test(), file("src/x.js", LabFileRole.STACK, "x"))))
                .extracting(FieldValidationError::field).contains("files[2].role");
    }

    @Test
    void settingsAreRangeChecked() {
        List<FieldValidationError> errors = errorsOf(new SaveLabProjectCommand("web-static", "s", 1, new BigDecimal("11"), 0, 5, 64, List.of(),
                List.of(editable(), test())));

        assertThat(errors).extracting(FieldValidationError::field)
                .contains("stackId", "estimatedMinutes", "passScore", "maxSubmissions", "timeLimitSec", "memoryLimitMb");
    }

    @Test
    void theTimeLimitCannotExceedTheStacksDefault() {
        assertThat(errorsOf(new SaveLabProjectCommand(null, "s", 30, null, null, 121, null, List.of(), List.of(editable(), test()))))
                .extracting(FieldValidationError::field).containsExactly("timeLimitSec");
    }

    @Test
    void savingWithTheCheckQueuesTheTwoRuns() {
        service.create(USER, COURSE, LESSON, "node-api");

        LabProjectAuthoringView view = service.save(USER, COURSE, LESSON, save(editable(), test()), true, null);

        assertThat(queued).extracting(LabRunRequested::purpose).containsExactlyInAnyOrder("VALIDATE_SOLUTION", "VALIDATE_STARTER");
        assertThat(view.validation()).isNotNull();
        assertThat(view.validation().contentHash()).isEqualTo(view.draft().draftHash());
    }

    @Test
    void aStaleIfMatchIsAConflictAndAMatchingOrAbsentOneSaves() {
        String hash = service.create(USER, COURSE, LESSON, "node-api").draft().draftHash();

        assertThatThrownBy(() -> service.save(USER, COURSE, LESSON, save(editable(), test()), false, "an-older-hash"))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.EDIT_CONFLICT));
        assertThat(labs.rows.get(LESSON).getDraftHash()).isEqualTo(hash);

        String saved = service.save(USER, COURSE, LESSON, save(editable(), test()), false, hash).draft().draftHash();
        assertThat(saved).isNotEqualTo(hash);
        service.save(USER, COURSE, LESSON, save(editable(), test()), false, null);
    }

    @Test
    void aCodeLabIsNotSavedAsAProject() {
        labs.save(LabLesson.builder().lessonId(LESSON).courseId(COURSE).build());

        assertThatThrownBy(() -> service.save(USER, COURSE, LESSON, save(editable(), test()), false, null)).isInstanceOf(BadRequestException.class);
        assertThat(service.kindOf(USER, COURSE, LESSON)).isEqualTo(LabKind.CODE);
        assertThat(service.kindOf(USER, COURSE, "no-lab")).isNull();
    }

    @Test
    void theStackCannotChangeAfterCreation() {
        assertThat(errorsOf(new SaveLabProjectCommand("python-pytest", "s", 30, null, null, null, null, List.of(), List.of(editable(), test()))))
                .extracting(FieldValidationError::field).contains("stackId");
    }

    @Test
    void theErrorShapeIsPhaseAs() {
        service.create(USER, COURSE, LESSON, "node-api");

        assertThatThrownBy(() -> service.save(USER, COURSE, LESSON, save(file("../x.js", LabFileRole.EDITABLE, "x")), false, null))
                .isInstanceOfSatisfying(BadRequestException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
                    assertThat(e.getProperties()).containsKey("errors");
                });
    }
}
