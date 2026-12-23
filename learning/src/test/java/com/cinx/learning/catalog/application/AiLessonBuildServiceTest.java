package com.cinx.learning.catalog.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.command.AiBuildCompletedCommand;
import com.cinx.learning.catalog.application.command.AttachAiLessonBuildCommand;
import com.cinx.learning.catalog.application.command.StartAiLessonBuildCommand;
import com.cinx.learning.catalog.application.event.LessonBuildCancelRequestedEvent;
import com.cinx.learning.catalog.application.event.LessonBuildFinishedEvent;
import com.cinx.learning.catalog.application.event.LessonBuildRequestedEvent;
import com.cinx.learning.catalog.application.query.AiLessonBuildView;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.LessonStyleSnapshot;
import com.cinx.learning.catalog.domain.AiBuildKind;
import com.cinx.learning.catalog.domain.AiBuildStatus;
import com.cinx.learning.catalog.domain.AiLessonBuild;
import com.cinx.learning.catalog.domain.AiLessonBuildRepository;
import com.cinx.learning.catalog.domain.Lesson;
import com.cinx.learning.catalog.domain.LessonPlacement;
import com.cinx.learning.catalog.domain.LessonRepository;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import com.cinx.learning.shared.domain.CourseMembershipRole;
import com.cinx.learning.shared.domain.LessonType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/** The lesson's row id is "row-1" and its stable id "lesson-1": everything keyed by lesson uses the stable one. */
@ExtendWith(MockitoExtension.class)
class AiLessonBuildServiceTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-24T09:00:00Z"), ZoneOffset.UTC);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 24, 9, 0);
    private static final ObjectMapper JSON = new ObjectMapper();

    @Mock
    private AiLessonBuildRepository builds;
    @Mock
    private ILessonService lessonService;
    @Mock
    private ICourseAccessService courseAccess;
    @Mock
    private LessonRepository lessons;
    @Mock
    private LessonDraftSource drafts;
    @Mock
    private AiVideoMinuteLedger ledger;
    @Mock
    private SubscriptionFeatureAccess features;
    @Mock
    private CatalogLookup catalogLookup;
    @Mock
    private CourseEvents events;
    @Mock
    private IArticleService articles;
    @Mock
    private IVideoService videos;
    @Mock
    private ISubtitleTrackService subtitleTracks;
    @Mock
    private ObjectStorage storage;
    @Mock
    private IInstructorVoiceService instructorVoices;
    @Mock
    private ICourseLessonStyleService lessonStyles;

    private AiLessonBuildService service;

    @BeforeEach
    void setUp() {
        AiVideoMinuteService minutes = new AiVideoMinuteService(ledger, features, catalogLookup, CLOCK);
        service = new AiLessonBuildService(builds, lessonService, courseAccess, lessons, drafts, minutes, events, articles, videos,
                subtitleTracks, storage, catalogLookup, instructorVoices, lessonStyles, new LessonStyleChecker(), CLOCK);
        lenient().doReturn(new LessonStyleSnapshot(JSON.createObjectNode().put("name", "Sao Mai"), 3)).when(lessonStyles).snapshot("c1");
        lenient().doReturn(Optional.of(CourseInfo.builder().id("c1").instructorId("owner-1").title("Java").build())).when(catalogLookup).course("c1");
        lenient().doAnswer(invocation -> {
            AiLessonBuild build = invocation.getArgument(0);
            if (build.getId() == null) {
                build.setId("build-1");
                build.setCreatedBy("author-1");
                build.setCreatedAt(NOW);
            }
            return build;
        }).when(builds).save(any());
        lenient().doAnswer(invocation -> "https://cdn.test/" + invocation.getArgument(0)).when(storage).publicUrl(anyString());
    }

    private void lesson(LessonType type) {
        Lesson lesson = Lesson.builder().stableId("lesson-1").title("Vòng lặp").lessonType(type).build();
        lesson.setId("row-1");
        lenient().doReturn(List.of(lesson)).when(lessons).findByCourseAndStableId("c1", "lesson-1");
    }

    private void plan(long minutes, long cap, boolean slides) {
        lenient().doReturn(Optional.of(minutes)).when(features).allowance(eq("owner-1"), eq("learning.instructor.ai-video.minutes"), any());
        lenient().doReturn(Optional.of(cap)).when(features).allowance(eq("owner-1"), eq("learning.instructor.ai-video.max-minutes"), any());
        lenient().doReturn(slides).when(features).hasFeature(eq("owner-1"), eq("learning.instructor.ai-slides"), any());
        lenient().doReturn(true).when(ledger).reserve(anyString(), anyString(), anyString(), anyLong(), anyLong(), any());
    }

    private static JsonNode scene(int seconds, String narration) {
        return JSON.createObjectNode().put("id", "s" + seconds).put("kind", "bullets").put("heading", "H").put("narration", narration).put("seconds", seconds);
    }

    private void draft(int version, JsonNode... scenes) {
        doReturn(Optional.of(new LessonDraftSource.Snapshot("draft-1", "c1", "lesson-1", "VIDEO", "vi", "vi-voice", version, List.of(scenes))))
                .when(drafts).find("draft-1");
    }

    private AiLessonBuild build(AiBuildKind kind, AiBuildStatus status, long held) {
        AiLessonBuild build = AiLessonBuild.builder().courseId("c1").lessonId("lesson-1").kind(kind).status(status).draftId("draft-1")
                .draftVersion(3).language("vi").heldMinutes(held).createdBy("author-1").build();
        build.setId("build-1");
        switch (kind) {
            case VIDEO -> {
                build.setVideoKey("courses/c1/lessons/lesson-1/ai-builds/build-1/lesson.mp4");
                build.setSubtitlesKey("courses/c1/lessons/lesson-1/ai-builds/build-1/subtitles.vtt");
            }
            case READING_PDF -> build.setPdfKey("courses/c1/lessons/lesson-1/ai-builds/build-1/lesson.pdf");
            case SLIDES -> {
                build.setPdfKey("courses/c1/lessons/lesson-1/ai-builds/build-1/slides.pdf");
                build.setPptxKey("courses/c1/lessons/lesson-1/ai-builds/build-1/slides.pptx");
            }
        }
        lenient().doReturn(Optional.of(build)).when(builds).findById("build-1");
        lenient().doReturn(Optional.of(build)).when(builds).findByIdAndLessonId("build-1", "lesson-1");
        return build;
    }

    private static AiBuildCompletedCommand videoDone(double seconds) {
        return new AiBuildCompletedCommand("build-1", List.of(
                new AiBuildCompletedCommand.File("video", "courses/c1/lessons/lesson-1/ai-builds/build-1/lesson.mp4", 5000L),
                new AiBuildCompletedCommand.File("subtitles", "courses/c1/lessons/lesson-1/ai-builds/build-1/subtitles.vtt", 300L)),
                seconds, "bundle-7");
    }

    // ---- start

    @Test
    void aVideoHoldsTheMinutesOfItsEstimatedLengthAndIsQueuedForTheWorker() {
        lesson(LessonType.VIDEO);
        plan(60, 15, false);
        draft(3, scene(50, "Xin chào"), scene(80, "Vòng lặp"));

        AiLessonBuildView view = service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", null));

        // 130 seconds hold 3 whole minutes
        verify(ledger).reserve("owner-1", "CM:2026-11", "build-1", 3, 60, NOW);
        assertThat(view.heldMinutes()).isEqualTo(3);
        assertThat(view.estimatedSeconds()).isEqualTo(130);
        assertThat(view.status()).isEqualTo("QUEUED");
        // the files do not exist yet, so no link is shown
        assertThat(view.files().videoUrl()).isNull();
        verify(lessonService).ensureLessonInstructor("author-1", "c1", "lesson-1", null);
        verify(lessons).findByCourseAndStableId("c1", "lesson-1");

        ArgumentCaptor<LessonBuildRequestedEvent> event = ArgumentCaptor.forClass(LessonBuildRequestedEvent.class);
        verify(events).publishLessonBuildRequested(event.capture());
        assertThat(event.getValue().buildId()).isEqualTo("build-1");
        assertThat(event.getValue().lessonId()).isEqualTo("lesson-1");
        assertThat(event.getValue().voice()).isEqualTo("vi-voice");
        assertThat(event.getValue().lessonTitle()).isEqualTo("Vòng lặp");
        assertThat(event.getValue().draftVersion()).isEqualTo(3);
        assertThat(event.getValue().scenes()).hasSize(2);
        assertThat(event.getValue().outputKeys().video()).isEqualTo("courses/c1/lessons/lesson-1/ai-builds/build-1/lesson.mp4");
        assertThat(event.getValue().outputKeys().subtitles()).isEqualTo("courses/c1/lessons/lesson-1/ai-builds/build-1/subtitles.vtt");
        assertThat(event.getValue().outputKeys().pdf()).isNull();
    }

    @Test
    void aVideoWithTheOwnVoiceCarriesTheCallersReadySampleKey() {
        lesson(LessonType.VIDEO);
        plan(60, 15, false);
        draft(3, scene(50, "Xin chào"));
        doReturn(Optional.of("instructors/author-1/voice/a.wav")).when(instructorVoices).readySampleKey("author-1");

        service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", "own"));

        ArgumentCaptor<LessonBuildRequestedEvent> event = ArgumentCaptor.forClass(LessonBuildRequestedEvent.class);
        verify(events).publishLessonBuildRequested(event.capture());
        assertThat(event.getValue().voice()).isEqualTo("own");
        assertThat(event.getValue().voiceSampleKey()).isEqualTo("instructors/author-1/voice/a.wav");
        verify(instructorVoices).readySampleKey("author-1");
        verifyNoMoreInteractions(instructorVoices);
    }

    @Test
    void theOwnVoiceFromTheDraftIsCheckedToo() {
        lesson(LessonType.VIDEO);
        plan(60, 15, false);
        doReturn(Optional.of(new LessonDraftSource.Snapshot("draft-1", "c1", "lesson-1", "VIDEO", "vi", "own", 3, List.of(scene(50, "Xin chào")))))
                .when(drafts).find("draft-1");
        doReturn(Optional.empty()).when(instructorVoices).readySampleKey("author-1");

        assertThatThrownBy(() -> service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", null)))
                .isInstanceOf(ConflictException.class).hasMessage("VOICE_NOT_READY");
    }

    @Test
    void theOwnVoiceNeedsAReadyVoiceAndStartsNothingWithout() {
        lesson(LessonType.VIDEO);
        plan(60, 15, false);
        draft(3, scene(50, "Xin chào"));
        doReturn(Optional.empty()).when(instructorVoices).readySampleKey("author-1");

        assertThatThrownBy(() -> service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", "own")))
                .isInstanceOfSatisfying(ConflictException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.EDIT_CONFLICT);
                    assertThat(e.getMessage()).isEqualTo("VOICE_NOT_READY");
                });
        verifyNoInteractions(events);
        verify(builds, never()).save(any());
        verify(ledger, never()).reserve(anyString(), anyString(), anyString(), anyLong(), anyLong(), any());
    }

    @Test
    void aPresetVoicePassesThroughWithoutTouchingTheOwnVoice() {
        lesson(LessonType.VIDEO);
        plan(60, 15, false);
        draft(3, scene(50, "Xin chào"));

        service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", "vieneu-ngoc"));

        ArgumentCaptor<LessonBuildRequestedEvent> event = ArgumentCaptor.forClass(LessonBuildRequestedEvent.class);
        verify(events).publishLessonBuildRequested(event.capture());
        assertThat(event.getValue().voice()).isEqualTo("vieneu-ngoc");
        assertThat(event.getValue().voiceSampleKey()).isNull();
        verifyNoInteractions(instructorVoices);
    }

    @Test
    void aVideoRefusedByThePlanStartsNothing() {
        lesson(LessonType.VIDEO);
        draft(3, scene(60, "Xin chào"));
        doReturn(Optional.empty()).when(features).allowance(eq("owner-1"), eq("learning.instructor.ai-video.minutes"), any());

        assertThatThrownBy(() -> service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", null)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED);
                    assertThat(e.getProperties()).containsEntry("reason", "NOT_IN_PLAN");
                });
        verifyNoInteractions(events);
    }

    @Test
    void aVideoOverThePlansPerVideoCapIsRefused() {
        lesson(LessonType.VIDEO);
        plan(60, 2, false);
        draft(3, scene(150, "Xin chào"));

        assertThatThrownBy(() -> service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", null)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.QUOTA_EXCEEDED);
                    assertThat(e.getProperties()).containsEntry("reason", "OVER_CAP");
                });
        verifyNoInteractions(events);
        verify(ledger, never()).reserve(anyString(), anyString(), anyString(), anyLong(), anyLong(), any());
    }

    @Test
    void aVideoWithNotEnoughMinutesLeftIsRefused() {
        lesson(LessonType.VIDEO);
        plan(60, 15, false);
        doReturn(false).when(ledger).reserve(anyString(), anyString(), anyString(), anyLong(), anyLong(), any());
        draft(3, scene(150, "Xin chào"));

        assertThatThrownBy(() -> service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", null)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.QUOTA_EXCEEDED);
                    assertThat(e.getProperties()).containsEntry("reason", "NO_MINUTES");
                });
        verifyNoInteractions(events);
    }

    @Test
    void aVideoSceneWithoutNarrationIsRefused() {
        lesson(LessonType.VIDEO);
        draft(3, scene(60, " "));

        assertThatThrownBy(() -> service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", null)))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(events, ledger);
    }

    @Test
    void aReadingPdfNeedsNoPlanAndHoldsNoMinutes() {
        lesson(LessonType.ARTICLE);
        doReturn(Optional.of(new LessonDraftSource.Snapshot("draft-1", "c1", "lesson-1", "ARTICLE", "en", null, 2, List.of(scene(0, "")))))
                .when(drafts).find("draft-1");

        AiLessonBuildView view = service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.READING_PDF, "draft-1", "ignored"));

        assertThat(view.heldMinutes()).isZero();
        verify(lessonService).ensureLessonInstructor("author-1", "c1", "lesson-1", null);
        verifyNoInteractions(ledger, features);
        ArgumentCaptor<LessonBuildRequestedEvent> event = ArgumentCaptor.forClass(LessonBuildRequestedEvent.class);
        verify(events).publishLessonBuildRequested(event.capture());
        assertThat(event.getValue().voice()).isNull();
        assertThat(event.getValue().outputKeys().pdf()).endsWith("/ai-builds/build-1/lesson.pdf");
    }

    private static final java.nio.file.Path STYLES = java.nio.file.Path.of("..", "contracts", "lesson-style");

    private static JsonNode contract(String file) throws Exception {
        return JSON.readTree(java.nio.file.Files.readString(STYLES.resolve(file)));
    }

    private void startWithLessonSet(JsonNode lessonSet) {
        lesson(LessonType.ARTICLE);
        doReturn(Optional.of(new LessonDraftSource.Snapshot("draft-1", "c1", "lesson-1", "ARTICLE", "en", null, 2,
                List.of(scene(0, "")), lessonSet))).when(drafts).find("draft-1");
        service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.READING_PDF, "draft-1", null));
    }

    @Test
    void theDraftsOwnLayoutSetReplacesTheCourseSetInTheSnapshotAndTheEvent() throws Exception {
        lessonStyleOf(contract("examples/cards-layout.json"));
        JsonNode lessonSet = contract("layouts/glow.json");

        startWithLessonSet(lessonSet);

        ArgumentCaptor<AiLessonBuild> saved = ArgumentCaptor.forClass(AiLessonBuild.class);
        verify(builds, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        AiLessonBuild build = saved.getAllValues().get(saved.getAllValues().size() - 1);
        JsonNode snapshot = JSON.readTree(build.getStyleSnapshot());
        assertThat(snapshot.get("layoutSet")).isEqualTo(lessonSet);
        // colours, font and the rest stay the course's
        assertThat(snapshot.get("palette")).isEqualTo(contract("examples/cards-layout.json").get("palette"));
        assertThat(build.getStyleVersion()).isEqualTo(3);
        ArgumentCaptor<LessonBuildRequestedEvent> event = ArgumentCaptor.forClass(LessonBuildRequestedEvent.class);
        verify(events).publishLessonBuildRequested(event.capture());
        assertThat(event.getValue().style().get("layoutSet")).isEqualTo(lessonSet);
    }

    @Test
    void aDraftWithoutALayoutSetKeepsTheCourseSetAsItWas() throws Exception {
        JsonNode course = contract("examples/cards-layout.json");
        lessonStyleOf(course);

        startWithLessonSet(JSON.nullNode());

        ArgumentCaptor<LessonBuildRequestedEvent> event = ArgumentCaptor.forClass(LessonBuildRequestedEvent.class);
        verify(events).publishLessonBuildRequested(event.capture());
        assertThat(event.getValue().style()).isEqualTo(course);
    }

    @Test
    void aLessonSetTheCheckerRefusesStopsTheExport() throws Exception {
        lessonStyleOf(contract("examples/cards-layout.json"));
        JsonNode broken = contract("layouts/glow.json").deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) broken.get("variants").get("title").get(0).get("regions").get(0).get("at"))
                .put("col", 24).put("colSpan", 2);

        assertThatThrownBy(() -> startWithLessonSet(broken)).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("runs past column 24");
        verify(events, org.mockito.Mockito.never()).publishLessonBuildRequested(any());
    }

    private void lessonStyleOf(JsonNode style) {
        doReturn(new LessonStyleSnapshot(style, 3)).when(lessonStyles).snapshot("c1");
    }

    @Test
    void everyBuildKeepsTheCourseStyleOfThatMomentAndSendsItToTheWorker() throws Exception {
        lesson(LessonType.ARTICLE);
        doReturn(Optional.of(new LessonDraftSource.Snapshot("draft-1", "c1", "lesson-1", "ARTICLE", "en", null, 2, List.of(scene(0, "")))))
                .when(drafts).find("draft-1");

        service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.READING_PDF, "draft-1", null));

        ArgumentCaptor<AiLessonBuild> saved = ArgumentCaptor.forClass(AiLessonBuild.class);
        verify(builds, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        AiLessonBuild build = saved.getAllValues().get(saved.getAllValues().size() - 1);
        assertThat(build.getStyleVersion()).isEqualTo(3);
        assertThat(JSON.readTree(build.getStyleSnapshot()).path("name").asText()).isEqualTo("Sao Mai");
        ArgumentCaptor<LessonBuildRequestedEvent> event = ArgumentCaptor.forClass(LessonBuildRequestedEvent.class);
        verify(events).publishLessonBuildRequested(event.capture());
        assertThat(event.getValue().style().path("name").asText()).isEqualTo("Sao Mai");
    }

    @Test
    void slidesAreRefusedWhenTheOwnersPlanLacksThem() {
        lesson(LessonType.ARTICLE);
        plan(0, 0, false);

        assertThatThrownBy(() -> service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.SLIDES, "draft-1", null)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED));
        verifyNoInteractions(events, drafts);
    }

    @Test
    void slidesAreQueuedWhenTheOwnersPlanHasThem() {
        lesson(LessonType.ARTICLE);
        plan(0, 0, true);
        draft(1, scene(0, ""));

        service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.SLIDES, "draft-1", null));

        ArgumentCaptor<LessonBuildRequestedEvent> event = ArgumentCaptor.forClass(LessonBuildRequestedEvent.class);
        verify(events).publishLessonBuildRequested(event.capture());
        assertThat(event.getValue().outputKeys().pdf()).endsWith("slides.pdf");
        assertThat(event.getValue().outputKeys().pptx()).endsWith("slides.pptx");
    }

    @Test
    void aLessonHasOneRunningBuildAtATime() {
        lesson(LessonType.VIDEO);
        plan(60, 15, false);
        doReturn(true).when(builds).existsByLessonIdAndStatusIn(eq("lesson-1"), anyList());

        assertThatThrownBy(() -> service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", null)))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getMessage()).isEqualTo("BUILD_ALREADY_RUNNING"));
        verifyNoInteractions(drafts, events, ledger);
    }

    @Test
    void aSecondExportThatRacesTheCheckIsRefusedByTheDatabaseKey() {
        lesson(LessonType.VIDEO);
        plan(60, 15, false);
        draft(3, scene(60, "Xin chào"));
        doThrow(new DataIntegrityViolationException("uk_ai_lesson_build_active_lesson")).when(builds).save(any());

        assertThatThrownBy(() -> service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", null)))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getMessage()).isEqualTo("BUILD_ALREADY_RUNNING"));
        verifyNoInteractions(events);
    }

    @Test
    void aDraftOfAnotherLessonIsNotFound() {
        lesson(LessonType.VIDEO);
        doReturn(Optional.of(new LessonDraftSource.Snapshot("draft-1", "c1", "other-lesson", "VIDEO", "vi", null, 1, List.of(scene(60, "x")))))
                .when(drafts).find("draft-1");

        assertThatThrownBy(() -> service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", null)))
                .isInstanceOf(NotFoundException.class);
        verifyNoInteractions(events, ledger);
    }

    @Test
    void aReadingPdfOnAVideoLessonIsABadRequestNotANotFound() {
        lesson(LessonType.VIDEO);

        assertThatThrownBy(() -> service.start("author-1", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.READING_PDF, "draft-1", null)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.LESSON_TYPE_INVALID));
        verifyNoInteractions(events, ledger);
    }

    @Test
    void someoneWhoCannotEditTheCourseStartsNothing() {
        doThrow(new ForbiddenException(ErrorCode.NOT_RESOURCE_OWNER, "no")).when(lessonService)
                .ensureLessonInstructor("intruder", "c1", "lesson-1", null);

        assertThatThrownBy(() -> service.start("intruder", "c1", "lesson-1", new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", null)))
                .isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(drafts, events, ledger, builds);
    }

    @Test
    void listCancelAndAttachRefuseSomeoneWhoCannotEditTheCourse() {
        doReturn(false).when(courseAccess).hasCourseCapability("intruder", "c1", CourseMembershipRole.EDITOR);
        doThrow(new ForbiddenException(ErrorCode.NOT_RESOURCE_OWNER, "no")).when(lessonService)
                .ensureLessonInstructor("intruder", "c1", "lesson-1", null);

        assertThatThrownBy(() -> service.list("intruder", "c1", "lesson-1")).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.cancel("intruder", "c1", "lesson-1", "build-1")).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.attach("intruder", "c1", "lesson-1", "build-1", new AttachAiLessonBuildCommand(null, false)))
                .isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(builds, events, ledger, videos, articles);
    }

    // ---- list

    @Test
    void listShowsTheBuildsNewestFirstWithTheAllowanceAndOnlyShowsLinksOfFilesThatExist() {
        plan(60, 15, true);
        doReturn(true).when(courseAccess).hasCourseCapability("author-1", "c1", CourseMembershipRole.EDITOR);
        doReturn(20L).when(ledger).committed("owner-1", "CM:2026-11");
        AiLessonBuild ready = build(AiBuildKind.SLIDES, AiBuildStatus.READY, 0);
        ready.setPptxBytes(10L);
        AiLessonBuild failed = AiLessonBuild.builder().courseId("c1").lessonId("lesson-1").kind(AiBuildKind.READING_PDF)
                .status(AiBuildStatus.FAILED).draftId("d").draftVersion(1).language("vi").pdfKey("k/never.pdf").build();
        failed.setId("build-0");
        doReturn(List.of(ready, failed)).when(builds).findByLessonIdOrderByCreatedAtDesc("lesson-1");

        var result = service.list("author-1", "c1", "lesson-1");

        assertThat(result.allowance().videoMinutesLeft()).isEqualTo(40);
        assertThat(result.allowance().slidesAllowed()).isTrue();
        assertThat(result.builds()).extracting(AiLessonBuildView::id).containsExactly("build-1", "build-0");
        assertThat(result.builds().get(0).files().pptxUrl()).isEqualTo("https://cdn.test/" + ready.getPptxKey());
        assertThat(result.builds().get(1).files().pdfUrl()).isNull();
    }

    // ---- cancel

    @Test
    void cancellingAQueuedBuildReleasesItsWholeHoldAtOnce() {
        build(AiBuildKind.VIDEO, AiBuildStatus.QUEUED, 3);
        doReturn(true).when(courseAccess).hasCourseCapability("author-1", "c1", CourseMembershipRole.EDITOR);

        AiLessonBuildView view = service.cancel("author-1", "c1", "lesson-1", "build-1");

        assertThat(view.status()).isEqualTo("CANCELLED");
        assertThat(view.chargedMinutes()).isZero();
        verify(ledger).release("build-1", NOW);
    }

    @Test
    void cancellingARunningBuildKeepsTheHoldUntilTheWorkerSaysWhatItRendered() {
        build(AiBuildKind.VIDEO, AiBuildStatus.RUNNING, 3);
        doReturn(true).when(courseAccess).hasCourseCapability("author-1", "c1", CourseMembershipRole.EDITOR);

        AiLessonBuildView view = service.cancel("author-1", "c1", "lesson-1", "build-1");

        assertThat(view.status()).isEqualTo("CANCELLED");
        assertThat(view.chargedMinutes()).isNull();
        verifyNoInteractions(ledger);
        verify(events).publishLessonBuildCancelRequested(new LessonBuildCancelRequestedEvent("build-1"));
    }

    @Test
    void aBuildThatAlreadyEndedCannotBeCancelled() {
        build(AiBuildKind.VIDEO, AiBuildStatus.READY, 3);
        doReturn(true).when(courseAccess).hasCourseCapability("author-1", "c1", CourseMembershipRole.EDITOR);

        assertThatThrownBy(() -> service.cancel("author-1", "c1", "lesson-1", "build-1")).isInstanceOf(ConflictException.class);
    }

    @Test
    void aBuildOfAnotherCourseIsNotFound() {
        AiLessonBuild other = build(AiBuildKind.VIDEO, AiBuildStatus.QUEUED, 3);
        other.setCourseId("another-course");
        doReturn(true).when(courseAccess).hasCourseCapability("author-1", "c1", CourseMembershipRole.EDITOR);

        assertThatThrownBy(() -> service.cancel("author-1", "c1", "lesson-1", "build-1")).isInstanceOf(NotFoundException.class);
        verifyNoInteractions(ledger);
    }

    // ---- results

    @Test
    void aFinishedVideoIsChargedItsMeasuredLengthAndTheAuthorIsTold() {
        build(AiBuildKind.VIDEO, AiBuildStatus.RUNNING, 3);
        lenient().doReturn(List.of(new LessonPlacement("c1", "Vòng lặp"))).when(lessons).findPlacementsByStableId("lesson-1");

        service.markCompleted(videoDone(95.2));

        verify(ledger).settle("build-1", 2L, NOW);
        ArgumentCaptor<AiLessonBuild> saved = ArgumentCaptor.forClass(AiLessonBuild.class);
        verify(builds).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(AiBuildStatus.READY);
        assertThat(saved.getValue().getChargedMinutes()).isEqualTo(2);
        assertThat(saved.getValue().getDurationSeconds()).isEqualTo(96);
        assertThat(saved.getValue().getRendererVersion()).isEqualTo("bundle-7");
        assertThat(saved.getValue().getVideoBytes()).isEqualTo(5000);
        ArgumentCaptor<LessonBuildFinishedEvent> event = ArgumentCaptor.forClass(LessonBuildFinishedEvent.class);
        verify(events).publishLessonBuildFinished(event.capture());
        assertThat(event.getValue().outcome()).isEqualTo("READY");
        assertThat(event.getValue().recipientUserId()).isEqualTo("author-1");
        assertThat(event.getValue().lessonTitle()).isEqualTo("Vòng lặp");
        assertThat(event.getValue().courseTitle()).isEqualTo("Java");
    }

    @Test
    void aVideoLongerThanWasHeldIsNeverChargedAboveTheHold() {
        build(AiBuildKind.VIDEO, AiBuildStatus.RUNNING, 2);

        service.markCompleted(videoDone(900));

        verify(ledger).settle("build-1", 2L, NOW);
        ArgumentCaptor<AiLessonBuild> saved = ArgumentCaptor.forClass(AiLessonBuild.class);
        verify(builds).save(saved.capture());
        assertThat(saved.getValue().getChargedMinutes()).isEqualTo(2);
    }

    @Test
    void aRedeliveredResultOfAnEndedBuildChangesNothing() {
        build(AiBuildKind.VIDEO, AiBuildStatus.READY, 3);

        service.markCompleted(videoDone(95));
        service.markFailed("build-1", "RENDER_FAILED", "late", null);

        verifyNoInteractions(ledger, events);
        verify(builds, never()).save(any());
    }

    @Test
    void aResultWithAFileAtAKeyTheRequestDidNotNameFailsTheBuildAndReleasesTheHold() {
        build(AiBuildKind.VIDEO, AiBuildStatus.RUNNING, 3);

        service.markCompleted(new AiBuildCompletedCommand("build-1", List.of(
                new AiBuildCompletedCommand.File("video", "somewhere/else.mp4", 1L)), 60.0, "b"));

        verify(ledger).release("build-1", NOW);
        ArgumentCaptor<LessonBuildFinishedEvent> event = ArgumentCaptor.forClass(LessonBuildFinishedEvent.class);
        verify(events).publishLessonBuildFinished(event.capture());
        assertThat(event.getValue().outcome()).isEqualTo("FAILED");
    }

    @Test
    void aWorkerFailureReleasesTheWholeHoldAndTellsTheAuthor() {
        build(AiBuildKind.VIDEO, AiBuildStatus.RUNNING, 3);

        service.markFailed("build-1", "RENDER_FAILED", "chrome crashed", 40);

        verify(ledger).release("build-1", NOW);
        verify(ledger, never()).settle(anyString(), any(), any());
        ArgumentCaptor<AiLessonBuild> saved = ArgumentCaptor.forClass(AiLessonBuild.class);
        verify(builds).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(AiBuildStatus.FAILED);
        assertThat(saved.getValue().getChargedMinutes()).isZero();
        assertThat(saved.getValue().getError()).isEqualTo("RENDER_FAILED: chrome crashed");
        verify(events).publishLessonBuildFinished(any());
    }

    @Test
    void aCancellationChargesTheRenderedPartAndSaysNothingToTheAuthor() {
        build(AiBuildKind.VIDEO, AiBuildStatus.CANCELLED, 5);

        service.markFailed("build-1", "CANCELLED", null, 130);

        verify(ledger).settle("build-1", 3L, NOW);
        verifyNoInteractions(events);
        ArgumentCaptor<AiLessonBuild> saved = ArgumentCaptor.forClass(AiLessonBuild.class);
        verify(builds).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(AiBuildStatus.CANCELLED);
        assertThat(saved.getValue().getChargedMinutes()).isEqualTo(3);
    }

    @Test
    void aCancellationNeverChargesAboveTheHold() {
        build(AiBuildKind.VIDEO, AiBuildStatus.CANCELLED, 2);

        service.markFailed("build-1", "CANCELLED", null, 3600);

        verify(ledger).settle("build-1", 2L, NOW);
    }

    @Test
    void aSystemFailureAfterTheAuthorCancelledStillReleasesEverything() {
        build(AiBuildKind.VIDEO, AiBuildStatus.CANCELLED, 4);

        service.markFailed("build-1", "RENDER_FAILED", "boom", 120);

        verify(ledger).release("build-1", NOW);
        verifyNoInteractions(events);
    }

    @Test
    void aResultAfterAQueuedCancellationTouchesNoMoney() {
        AiLessonBuild cancelled = build(AiBuildKind.VIDEO, AiBuildStatus.CANCELLED, 3);
        cancelled.setChargedMinutes(0L);

        service.markFailed("build-1", "CANCELLED", null, 50);
        service.markCompleted(videoDone(60));

        verifyNoInteractions(ledger, events);
    }

    @Test
    void aVideoThatFinishedJustAfterARunningCancellationIsChargedOnlyForWhatWasRenderedAndStaysCancelled() {
        build(AiBuildKind.VIDEO, AiBuildStatus.CANCELLED, 3);

        service.markCompleted(videoDone(95));

        verify(ledger).settle("build-1", 2L, NOW);
        ArgumentCaptor<AiLessonBuild> saved = ArgumentCaptor.forClass(AiLessonBuild.class);
        verify(builds).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(AiBuildStatus.CANCELLED);
        verifyNoInteractions(events);
    }

    @Test
    void aFinishedReadingPdfSpendsNoMinutes() {
        AiLessonBuild pdf = build(AiBuildKind.READING_PDF, AiBuildStatus.QUEUED, 0);

        service.markCompleted(new AiBuildCompletedCommand("build-1", List.of(
                new AiBuildCompletedCommand.File("pdf", pdf.getPdfKey(), 900L)), null, "bundle-7"));

        verifyNoInteractions(ledger);
        assertThat(pdf.getStatus()).isEqualTo(AiBuildStatus.READY);
        assertThat(pdf.getPdfBytes()).isEqualTo(900);
        verify(events).publishLessonBuildFinished(any());
    }

    @Test
    void progressRaisesThePercentAndIsIgnoredOnceTheBuildEnded() {
        AiLessonBuild running = build(AiBuildKind.VIDEO, AiBuildStatus.QUEUED, 3);

        service.markProgress("build-1", 40);
        service.markProgress("build-1", 25);

        assertThat(running.getStatus()).isEqualTo(AiBuildStatus.RUNNING);
        assertThat(running.getPercent()).isEqualTo(40);

        running.setStatus(AiBuildStatus.CANCELLED);
        service.markProgress("build-1", 90);
        assertThat(running.getPercent()).isEqualTo(40);
    }

    // ---- attach

    @Test
    void aBuildWhoseDraftMovedOnCannotBeAttached() {
        build(AiBuildKind.VIDEO, AiBuildStatus.READY, 3);
        draft(4, scene(60, "Xin chào"));

        assertThatThrownBy(() -> service.attach("author-1", "c1", "lesson-1", "build-1", new AttachAiLessonBuildCommand(null, false)))
                .isInstanceOfSatisfying(ConflictException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.EDIT_CONFLICT);
                    assertThat(e.getMessage()).isEqualTo("BUILD_STALE");
                });
        verifyNoInteractions(videos, articles, subtitleTracks);
        verify(builds, never()).save(any());
    }

    @Test
    void aBuildWhoseDraftIsGoneCannotBeAttached() {
        build(AiBuildKind.READING_PDF, AiBuildStatus.READY, 0);
        doReturn(Optional.empty()).when(drafts).find("draft-1");

        assertThatThrownBy(() -> service.attach("author-1", "c1", "lesson-1", "build-1", new AttachAiLessonBuildCommand(null, false)))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getMessage()).isEqualTo("BUILD_STALE"));
    }

    @Test
    void onlyAReadyBuildCanBeAttached() {
        build(AiBuildKind.VIDEO, AiBuildStatus.RUNNING, 3);

        assertThatThrownBy(() -> service.attach("author-1", "c1", "lesson-1", "build-1", new AttachAiLessonBuildCommand(null, false)))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getMessage()).isEqualTo("BUILD_NOT_READY"));
        verifyNoInteractions(videos, articles, subtitleTracks);
    }

    @Test
    void attachingAVideoMakesItTheLessonsVideoWithItsOwnSubtitleTrackAndNoSubtitleJob() {
        AiLessonBuild video = build(AiBuildKind.VIDEO, AiBuildStatus.READY, 3);
        video.setVideoBytes(5000L);
        video.setSubtitlesBytes(300L);
        video.setDurationSeconds(96);
        draft(3, scene(60, "Xin chào"));
        lesson(LessonType.VIDEO);

        AiLessonBuildView view = service.attach("author-1", "c1", "lesson-1", "build-1", new AttachAiLessonBuildCommand(null, true));

        verify(lessonService).ensureLessonInstructor("author-1", "c1", "lesson-1", LessonType.VIDEO);
        verify(videos).attachAiVideo("lesson-1", video.getVideoKey(), "Vòng lặp.mp4", "video/mp4", 5000L, 96, true);
        verify(subtitleTracks).attachAiTrack("lesson-1", "vi", video.getSubtitlesKey(), 300L);
        assertThat(view.status()).isEqualTo("ATTACHED");
        assertThat(video.getAttachedLessonId()).isEqualTo("lesson-1");
        assertThat(video.getAttachedAt()).isEqualTo(NOW);
    }

    @Test
    void attachingAReadingPdfMakesItTheTargetArticlesFile() {
        AiLessonBuild pdf = build(AiBuildKind.SLIDES, AiBuildStatus.READY, 0);
        pdf.setPdfBytes(900L);
        draft(3, scene(0, ""));
        Lesson target = Lesson.builder().stableId("article-9").title("Slides").lessonType(LessonType.ARTICLE).build();
        target.setId("row-9");
        doReturn(List.of(target)).when(lessons).findByCourseAndStableId("c1", "article-9");

        service.attach("author-1", "c1", "lesson-1", "build-1", new AttachAiLessonBuildCommand("article-9", false));

        verify(lessonService).ensureLessonInstructor("author-1", "c1", "lesson-1", null);
        verify(lessonService).ensureLessonInstructor("author-1", "c1", "article-9", LessonType.ARTICLE);
        verify(articles).attachAiFile("article-9", pdf.getPdfKey(), "Slides.pdf", "application/pdf", 900L, false);
        verifyNoInteractions(videos, subtitleTracks);
        assertThat(pdf.getStatus()).isEqualTo(AiBuildStatus.ATTACHED);
        assertThat(pdf.getAttachedLessonId()).isEqualTo("article-9");
    }

    @Test
    void anArticleThatAlreadyHasAFileAnswers409AndTheBuildStaysReady() {
        AiLessonBuild pdf = build(AiBuildKind.READING_PDF, AiBuildStatus.READY, 0);
        draft(3, scene(0, ""));
        lesson(LessonType.ARTICLE);
        doThrow(new ConflictException(ErrorCode.RESOURCE_ALREADY_EXISTS, "LESSON_HAS_FILE")).when(articles)
                .attachAiFile(eq("lesson-1"), anyString(), anyString(), anyString(), any(), eq(false));

        assertThatThrownBy(() -> service.attach("author-1", "c1", "lesson-1", "build-1", new AttachAiLessonBuildCommand(null, false)))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getMessage()).isEqualTo("LESSON_HAS_FILE"));
        assertThat(pdf.getStatus()).isEqualTo(AiBuildStatus.READY);
        verify(builds, never()).save(any());
    }

    // ---- purge

    @Test
    void thePurgeDeletesFilesThenRowsAndReleasesAHoldThatNeverClosed() {
        AiLessonBuild video = build(AiBuildKind.VIDEO, AiBuildStatus.CANCELLED, 3);
        doReturn(List.of(video)).when(builds).findFinishedBefore(anyList(), eq(NOW.minusDays(30)), eq(200));
        doReturn(0).when(storage).deleteObjects(anyList());

        assertThat(service.purgeExpired()).isEqualTo(1);

        verify(ledger).release("build-1", NOW);
        verify(storage).deleteObjects(List.of(video.getVideoKey(), video.getSubtitlesKey()));
        verify(builds).deleteAll(List.of(video));
    }

    @Test
    void thePurgeKeepsTheRowsWhenTheStoreDidNotDeleteEveryObject() {
        AiLessonBuild pdf = build(AiBuildKind.READING_PDF, AiBuildStatus.FAILED, 0);
        doReturn(List.of(pdf)).when(builds).findFinishedBefore(anyList(), any(), eq(200));
        doReturn(1).when(storage).deleteObjects(anyList());

        assertThat(service.purgeExpired()).isZero();

        verify(builds, never()).deleteAll(any());
    }

    @Test
    void thePurgeNeverTouchesAttachedBuilds() {
        doReturn(List.of()).when(builds).findFinishedBefore(anyList(), any(), eq(200));

        assertThat(service.purgeExpired()).isZero();

        ArgumentCaptor<List<AiBuildStatus>> statuses = ArgumentCaptor.forClass(List.class);
        verify(builds).findFinishedBefore(statuses.capture(), any(), eq(200));
        assertThat(statuses.getValue()).containsExactlyInAnyOrder(AiBuildStatus.READY, AiBuildStatus.FAILED, AiBuildStatus.CANCELLED);
        verifyNoMoreInteractions(storage);
    }

    @Test
    void aBuildTheWorkerStoppedReportingOnFailsAndGetsItsMinutesBack() {
        AiLessonBuild running = build(AiBuildKind.VIDEO, AiBuildStatus.RUNNING, 3);
        doReturn(List.of(running)).when(builds).findIdleSince(eq(List.of(AiBuildStatus.QUEUED, AiBuildStatus.RUNNING)),
                eq(NOW.minusHours(3)), eq(200));
        doReturn(List.of()).when(builds).findIdleSince(eq(List.of(AiBuildStatus.CANCELLED)), any(), eq(200));

        assertThat(service.sweepStuck()).isEqualTo(1);

        verify(ledger).release("build-1", NOW);
        assertThat(running.getStatus()).isEqualTo(AiBuildStatus.FAILED);
        assertThat(running.getChargedMinutes()).isZero();
    }

    @Test
    void aBuildCancelledWhileRunningWithNoReportIsChargedNothing() {
        AiLessonBuild cancelled = build(AiBuildKind.VIDEO, AiBuildStatus.CANCELLED, 3);
        doReturn(List.of()).when(builds).findIdleSince(eq(List.of(AiBuildStatus.QUEUED, AiBuildStatus.RUNNING)), any(), eq(200));
        doReturn(List.of(cancelled)).when(builds).findIdleSince(eq(List.of(AiBuildStatus.CANCELLED)), any(), eq(200));

        assertThat(service.sweepStuck()).isEqualTo(1);

        verify(ledger).release("build-1", NOW);
        assertThat(cancelled.getChargedMinutes()).isZero();
    }

    @Test
    void onlyAVideoExportCarriesAChatTurn() {
        lesson(LessonType.ARTICLE);
        assertThatThrownBy(() -> service.start("author-1", "c1", "lesson-1",
                new StartAiLessonBuildCommand(AiBuildKind.READING_PDF, "draft-1", null, "turn-1", false)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void allowingTheSameChatCardTwiceReturnsTheBuildItStarted() {
        lesson(LessonType.VIDEO);
        AiLessonBuild started = build(AiBuildKind.VIDEO, AiBuildStatus.RUNNING, 3);
        started.setChatTurnId("turn-1");
        started.setCreatedAt(NOW);
        doReturn(List.of(started)).when(builds).findByLessonIdOrderByCreatedAtDesc("lesson-1");

        AiLessonBuildView view = service.start("author-1", "c1", "lesson-1",
                new StartAiLessonBuildCommand(AiBuildKind.VIDEO, "draft-1", null, "turn-1", true));

        assertThat(view.id()).isEqualTo("build-1");
        verify(builds, never()).save(any());
    }
}
