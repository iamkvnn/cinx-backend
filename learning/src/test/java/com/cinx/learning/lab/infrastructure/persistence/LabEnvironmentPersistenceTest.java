package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabRecipe;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabReviewStatus;
import com.cinx.learning.lab.domain.LabSession;
import com.cinx.learning.lab.domain.LabStep;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LabEnvironmentPersistenceTest {
    private final LabLessonPersistenceMapper lessons = Mappers.getMapper(LabLessonPersistenceMapper.class);
    private final LabAttemptPersistenceMapper attemptMapper = Mappers.getMapper(LabAttemptPersistenceMapper.class);
    private final LabSessionPersistenceMapper sessionMapper = Mappers.getMapper(LabSessionPersistenceMapper.class);
    private final LabStepHintsConverter hints = new LabStepHintsConverter();

    @Test
    void anEnvironmentDraftKeepsItsMachineAndTasksThroughTheEntity() {
        LabLesson lab = LabLesson.builder().lessonId("l1").kind(LabKind.ENVIRONMENT).environmentId("ubuntu-node").setupScript("apt-get update")
                .sessionMinutes(45).previewPorts(new ArrayList<>(List.of(new LabPreviewPort(3000, "API")))).workDir("/home/learner/app")
                .steps(new ArrayList<>(List.of(LabStep.builder().id("s1").position(0).title("Install").body("b").checkScript("c").solveScript("s")
                        .hints(new ArrayList<>(List.of("h1", "h2"))).build()))).build();

        LabLessonJpaEntity entity = lessons.toEntity(lab);
        LabLesson back = lessons.toDomain(entity);

        assertThat(entity.getSteps()).singleElement().satisfies(row -> {
            assertThat(row.getCheckScript()).isEqualTo("c");
            assertThat(row.getSolveScript()).isEqualTo("s");
            assertThat(row.getHints()).isEqualTo("[\"h1\",\"h2\"]");
        });
        assertThat(back.getEnvironmentId()).isEqualTo("ubuntu-node");
        assertThat(back.getSetupScript()).isEqualTo("apt-get update");
        assertThat(back.getSessionMinutes()).isEqualTo(45);
        assertThat(back.getPreviewPorts()).containsExactly(new LabPreviewPort(3000, "API"));
        assertThat(back.getWorkDir()).isEqualTo("/home/learner/app");
        assertThat(back.getSteps()).singleElement().satisfies(s -> {
            assertThat(s.getId()).isEqualTo("s1");
            assertThat(s.getTitle()).isEqualTo("Install");
            assertThat(s.getHints()).containsExactly("h1", "h2");
        });
    }

    @Test
    void anUpdateReplacesTheTaskListOnTheStoredRowAndKeepsItsKey() {
        LabLessonJpaEntity stored = lessons.toEntity(LabLesson.builder().lessonId("l1").courseId("c1").kind(LabKind.ENVIRONMENT)
                .steps(new ArrayList<>(List.of(LabStep.builder().id("old").title("t").body("").checkScript("").solveScript("").build()))).build());

        lessons.update(stored, LabLesson.builder().lessonId("ignored").courseId("ignored").kind(LabKind.ENVIRONMENT)
                .steps(new ArrayList<>(List.of(LabStep.builder().id("new").title("t").body("").checkScript("").solveScript("").build()))).build());

        assertThat(stored.getLessonId()).isEqualTo("l1");
        assertThat(stored.getSteps()).extracting(LabStepRow::getId).containsExactly("new");
    }

    @Test
    void theHintsAreStoredAsAJsonArray() {
        assertThat(hints.convertToDatabaseColumn(List.of("a", "b \"quoted\""))).isEqualTo("[\"a\",\"b \\\"quoted\\\"\"]");
        assertThat(hints.convertToEntityAttribute("[\"a\",\"b\"]")).containsExactly("a", "b");
        assertThat(hints.convertToEntityAttribute(null)).isEmpty();
        assertThat(hints.convertToDatabaseColumn(null)).isEqualTo("[]");
    }

    @Test
    void anAttemptKeepsItsSessionAndASessionItsTimes() {
        LabAttempt attempt = LabAttempt.builder().lessonId("l1").releaseId("r1").userId("u1").runtimeId("ubuntu-base")
                .purpose(LabAttemptPurpose.VALIDATE_ENVIRONMENT).source("").sessionId("s1").status(LabAttemptStatus.QUEUED)
                .createdAt(LocalDateTime.now()).build();
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 8, 0);
        LabSession session = LabSession.builder().lessonId("l1").releaseId("r1").userId("u1").purpose(LabSession.Purpose.AUTHOR)
                .status(LabSession.Status.READY).stage(LabSession.Stage.SETUP).endReason(LabSession.EndReason.IDLE).detail("d").minutesHeld(60)
                .minutesUsed(7).idleMinutes(30).createdAt(at).queuedAt(at).lastSeenAt(at).startingAt(at).startedAt(at).expiresAt(at).endedAt(at).build();

        assertThat(attemptMapper.toDomain(attemptMapper.toEntity(attempt)).getSessionId()).isEqualTo("s1");
        LabSession back = sessionMapper.toDomain(sessionMapper.toEntity(session));
        assertThat(back).usingRecursiveComparison().isEqualTo(session);
    }

    @Test
    void aCheckKeepsItsEnvironmentResultThroughItsJson() {
        LabCheckConverter converter = new LabCheckConverter();
        LabCheck check = LabCheck.queuedEnvironment(LocalDateTime.of(2026, 11, 15, 8, 0)).recordEnvironment(
                new LabCheck.Environment(true, "log", 5, List.of(new LabCheck.EnvironmentStep("a", false, "m", true, null, true, null))),
                List.of("a"), LocalDateTime.of(2026, 11, 15, 8, 1));

        assertThat(converter.convertToEntityAttribute(converter.convertToDatabaseColumn(check))).isEqualTo(check);
    }

    @Test
    void theProfileAndTheRecipeSurviveTheEntityAndAnEmptyRecipeIsStoredAsNull() {
        LabRecipe recipe = new LabRecipe(List.of("curl"), List.of(new LabRecipe.Service("nginx", false)), List.of(new LabRecipe.File("a/b.txt", "hi", true)), "echo");
        LabLesson lab = LabLesson.builder().lessonId("l1").kind(LabKind.ENVIRONMENT).machineProfile(LabMachineProfile.ROOT).recipe(recipe).build();

        LabLesson back = lessons.toDomain(lessons.toEntity(lab));

        assertThat(back.getMachineProfile()).isEqualTo(LabMachineProfile.ROOT);
        assertThat(back.getRecipe()).isEqualTo(recipe);
        LabLesson plain = LabLesson.builder().lessonId("l2").kind(LabKind.CODE).build();
        assertThat(plain.getMachineProfile()).isEqualTo(LabMachineProfile.STANDARD);
        assertThat(lessons.toEntity(plain).getMachineProfile()).isEqualTo(LabMachineProfile.STANDARD);
        assertThat(lessons.toDomain(lessons.toEntity(plain)).getRecipe()).isEqualTo(LabRecipe.EMPTY);
    }

    @Test
    void theRecipeIsStoredAsJsonAndANullColumnReadsAsEmpty() {
        LabRecipeConverter converter = new LabRecipeConverter();
        LabRecipe recipe = new LabRecipe(List.of("jq"), List.of(new LabRecipe.Service("redis", true)), List.of(), "x");

        String stored = converter.convertToDatabaseColumn(recipe);

        assertThat(stored).contains("\"packages\":[\"jq\"]").contains("\"learnerEditable\":true").doesNotContain("\"empty\"");
        assertThat(converter.convertToEntityAttribute(stored)).isEqualTo(recipe);
        assertThat(converter.convertToDatabaseColumn(LabRecipe.EMPTY)).isNull();
        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToEntityAttribute(null)).isEqualTo(LabRecipe.EMPTY);
        assertThat(converter.convertToEntityAttribute("  ")).isEqualTo(LabRecipe.EMPTY);
        assertThat(converter.convertToEntityAttribute("{\"packages\":null,\"services\":null}")).isEqualTo(LabRecipe.EMPTY);
    }

    @Test
    void aReleaseKeepsItsReviewThroughTheEntityAndAnUpdateWritesItOnTheStoredRow() {
        LabReleasePersistenceMapper mapper = Mappers.getMapper(LabReleasePersistenceMapper.class);
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 8, 0);
        LabRelease release = LabRelease.builder().lessonId("l1").number(2).contentHash("h").bundle("{}").status(LabReleaseStatus.VALIDATED)
                .createdBy("u1").createdAt(at).reviewStatus(LabReviewStatus.PENDING_REVIEW).reviewSubmittedBy("u1").reviewSubmittedAt(at).build();

        LabReleaseJpaEntity entity = mapper.toEntity(release);

        assertThat(entity.getReviewStatus()).isEqualTo(LabReviewStatus.PENDING_REVIEW);
        assertThat(LabRelease.builder().build().getReviewStatus()).isEqualTo(LabReviewStatus.NOT_REQUIRED);
        LabRelease decided = mapper.toDomain(entity);
        decided.setReviewStatus(LabReviewStatus.REJECTED);
        decided.setReviewReason("no");
        decided.setReviewedBy("admin");
        decided.setReviewedAt(at.plusHours(1));
        mapper.update(entity, decided);
        LabRelease back = mapper.toDomain(entity);
        assertThat(back.getReviewStatus()).isEqualTo(LabReviewStatus.REJECTED);
        assertThat(back.getReviewReason()).isEqualTo("no");
        assertThat(back.getReviewedBy()).isEqualTo("admin");
        assertThat(back.getReviewedAt()).isEqualTo(at.plusHours(1));
        assertThat(back.getReviewSubmittedBy()).isEqualTo("u1");
    }
}
