package com.cinx.learning.lab.application;

import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.lab.application.kind.CodeLabTutor;
import com.cinx.learning.lab.application.kind.EnvironmentLabTutor;
import com.cinx.learning.lab.application.kind.LabKindTutors;
import com.cinx.learning.lab.application.kind.ProjectLabTutor;
import com.cinx.learning.lab.application.query.LabAttemptSummaryView;
import com.cinx.learning.lab.application.query.LabAttemptView;
import com.cinx.learning.lab.application.query.LabEnvironmentAttemptSummaryView;
import com.cinx.learning.lab.application.query.LabEnvironmentAttemptView;
import com.cinx.learning.lab.application.query.LabEnvironmentLearnerView;
import com.cinx.learning.lab.application.query.LabLearnerView;
import com.cinx.learning.lab.application.query.LabProjectLearnerView;
import com.cinx.learning.lab.application.query.LabTutorContextView;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabCaseStatus;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabRunOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LabTutorContextServiceTest {
    private static final String USER = "learner-1";
    private static final String LESSON = "lesson-stable";
    private static final String COURSE = "c1";
    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 16, 9, 0);

    private final LabAttemptService base = mock(LabAttemptService.class);
    private final ILabAttemptService code = mock(ILabAttemptService.class);
    private final ILabProjectAttemptService projects = mock(ILabProjectAttemptService.class);
    private final ILabEnvironmentAttemptService environments = mock(ILabEnvironmentAttemptService.class);
    private final CatalogLookup catalog = mock(CatalogLookup.class);
    private final LabTutorContextService service = new LabTutorContextService(base,
            new LabKindTutors(List.of(new CodeLabTutor(code), new ProjectLabTutor(projects), new EnvironmentLabTutor(environments))), catalog);

    @BeforeEach
    void lessonTitle() {
        when(catalog.readableLessonsByStableId(COURSE, LESSON)).thenReturn(List.of(LessonInfo.builder().id("row-1").stableId(LESSON).title("Đảo chuỗi").build()));
    }

    private void lab(LabKind kind, boolean tutor) {
        when(base.access(USER, LESSON)).thenReturn(LabLesson.builder().lessonId(LESSON).courseId(COURSE).kind(kind).tutorEnabled(tutor).build());
    }

    @Test
    void aLabWithCozxOffAnswers403AndReadsNothingElse() {
        lab(LabKind.CODE, false);

        assertThatThrownBy(() -> service.context(USER, LESSON))
                .isInstanceOf(ForbiddenException.class)
                .satisfies(e -> assertThat(((ForbiddenException) e).getErrorCode()).isEqualTo(ErrorCode.LAB_TUTOR_DISABLED));
        verify(code, never()).view(anyString(), anyString());
        verify(code, never()).attempts(anyString(), anyString());
    }

    @Test
    void aCodeLabGivesTheVisibleTestsAndTheNewestGradedAttemptsFailures() {
        lab(LabKind.CODE, true);
        when(code.view(USER, LESSON)).thenReturn(codeView("Viết hàm đảo chuỗi"));
        when(code.attempts(USER, LESSON)).thenReturn(List.of(
                new LabAttemptSummaryView("a3", LabAttemptPurpose.RUN, "python", LabAttemptStatus.RUNNING, null, null, 0, 2, AT),
                new LabAttemptSummaryView("a2", LabAttemptPurpose.SUBMIT, "python", LabAttemptStatus.DONE, new BigDecimal("5.00"), false, 1, 2, AT)));
        when(code.attempt(USER, "a2")).thenReturn(new LabAttemptView("a2", LESSON, LabAttemptPurpose.SUBMIT, "python", LabAttemptStatus.DONE,
                LabRunOutcome.OK, null, null, null, List.of(
                        new LabAttemptView.CaseResult("t1", "Chuỗi rỗng", true, LabCaseStatus.PASSED, 3, 100, 1, "", "", "", ""),
                        new LabAttemptView.CaseResult("t2", "Có dấu", true, LabCaseStatus.WRONG_ANSWER, 3, 100, 1, "abc", "cba", "abc", "")),
                new BigDecimal("5.00"), false, AT, AT));

        LabTutorContextView view = service.context(USER, LESSON);

        assertThat(view.lessonTitle()).isEqualTo("Đảo chuỗi");
        assertThat(view.courseId()).isEqualTo(COURSE);
        assertThat(view.items()).containsExactly("Chuỗi rỗng", "Có dấu");
        assertThat(view.latest().id()).isEqualTo("a2");
        assertThat(view.latest().failures()).singleElement().satisfies(f -> {
            assertThat(f.name()).isEqualTo("Có dấu");
            assertThat(f.status()).isEqualTo("WRONG_ANSWER");
            assertThat(f.message()).isEqualTo("expected: cba\nactual: abc");
        });
    }

    @Test
    void anEnvironmentLabNamesItsTasksAndTheFailedChecksMessages() {
        lab(LabKind.ENVIRONMENT, true);
        when(environments.view(USER, LESSON)).thenReturn(new LabEnvironmentLearnerView(LESSON, "r1", LabKind.ENVIRONMENT, "Đặt nginx trước app", null,
                List.of(new LabEnvironmentLearnerView.Step("s1", "Cài nginx", "b", List.of()), new LabEnvironmentLearnerView.Step("s2", "Proxy tới :3000", "b", List.of())),
                30, 60, 15, List.of(), "/home/learner/lab", new BigDecimal("5.00"), null, 1, null, false, 100L, null, List.of(), false, true));
        when(environments.attempts(USER, LESSON)).thenReturn(List.of(
                new LabEnvironmentAttemptSummaryView("e1", LabAttemptStatus.DONE, new BigDecimal("5.00"), false, 1, 2, AT)));
        when(environments.attempt(USER, "e1")).thenReturn(new LabEnvironmentAttemptView("e1", LESSON, "sess", LabAttemptPurpose.SUBMIT,
                LabAttemptStatus.DONE, LabRunOutcome.OK, List.of(new LabEnvironmentAttemptView.StepResult("s1", true, "ok", 10),
                new LabEnvironmentAttemptView.StepResult("s2", false, "curl :80 trả 502", 10)), new BigDecimal("5.00"), false, 20L, AT, AT));

        LabTutorContextView view = service.context(USER, LESSON);

        assertThat(view.kind()).isEqualTo(LabKind.ENVIRONMENT);
        assertThat(view.items()).containsExactly("Cài nginx", "Proxy tới :3000");
        assertThat(view.latest().log()).isNull();
        assertThat(view.latest().failures()).containsExactly(new LabTutorContextView.Failure("Proxy tới :3000", "FAILED", "curl :80 trả 502"));
    }

    @Test
    void aProjectBeforeItsFirstAttemptHasNoLatestAndCutsALongStatement() {
        lab(LabKind.PROJECT, true);
        when(projects.view(USER, LESSON)).thenReturn(new LabProjectLearnerView(LESSON, "r1", LabKind.PROJECT, "x".repeat(9000), null, 30,
                new BigDecimal("5.00"), 120, 1024, List.of(new LabProjectLearnerView.File("src/a.js", LabFileRole.EDITABLE, "start")),
                List.of(new LabProjectLearnerView.TestRef("t::a", "test/a.test.js", "cộng hai số")), 3, List.of(), null, 0, null, false,
                Map.of(), null, new LabProjectLearnerView.OwnFiles(20, 1024), true));
        when(projects.attempts(USER, LESSON)).thenReturn(List.of());

        LabTutorContextView view = service.context(USER, LESSON);

        assertThat(view.latest()).isNull();
        assertThat(view.items()).containsExactly("test/a.test.js › cộng hai số");
        assertThat(view.statement()).hasSize(LabTutorContextService.STATEMENT_CHARS + 1).endsWith("…");
    }

    private static LabLearnerView codeView(String statement) {
        return new LabLearnerView(LESSON, "r1", statement, LabMode.PROGRAM, null, 20, new BigDecimal("5.00"), 2000, 256, null, List.of(),
                List.of(new LabLearnerView.VisibleCase("t1", "Chuỗi rỗng", "", ""), new LabLearnerView.VisibleCase("t2", "Có dấu", "abc", "cba")),
                3, List.of(), null, 1, null, false, Map.of(), null, null, true);
    }
}
