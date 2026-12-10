package com.cinx.learning.catalog.application;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.learning.catalog.application.command.AiBuildCompletedCommand;
import com.cinx.learning.catalog.application.command.SaveInstructorVoiceCommand;
import com.cinx.learning.catalog.application.event.LessonBuildRequestedEvent;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.CourseInstructorMembershipInfo;
import com.cinx.learning.catalog.application.query.InstructorVoiceUploadView;
import com.cinx.learning.catalog.application.query.InstructorVoiceView;
import com.cinx.learning.catalog.application.query.UserView;
import com.cinx.learning.catalog.domain.InstructorVoice;
import com.cinx.learning.catalog.domain.InstructorVoiceRepository;
import com.cinx.learning.catalog.domain.InstructorVoiceStatus;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import com.cinx.learning.shared.application.UpstreamCallException;
import com.cinx.learning.shared.domain.CourseMembershipRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class InstructorVoiceServiceTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-25T09:00:00Z"), ZoneOffset.UTC);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 25, 9, 0);
    private static final String MINUTES = "learning.instructor.ai-video.minutes";
    private static final String PREFIX = "instructors/u1/voice/";
    private static final String CONSENT = "Tôi là Nguyễn Văn A, tôi đồng ý để Cinx dùng giọng của tôi đọc bài giảng của tôi.";

    @Mock
    private InstructorVoiceRepository voices;
    @Mock
    private CatalogLookup catalogLookup;
    @Mock
    private SubscriptionFeatureAccess features;
    @Mock
    private InstructorDirectory instructors;
    @Mock
    private ObjectStorage storage;
    @Mock
    private CourseEvents events;
    @Mock
    private AiVideoMinuteLedger ledger;

    private InstructorVoiceService service;

    @BeforeEach
    void setUp() {
        AiVideoMinuteService minutes = new AiVideoMinuteService(ledger, features, catalogLookup, CLOCK);
        service = new InstructorVoiceService(voices, catalogLookup, minutes, instructors, storage, events, CLOCK);
        lenient().doReturn(ApiResponse.success("ok", new UserView("u1", "Nguyễn Văn A", "a@x.vn", null, null, null, null)))
                .when(instructors).getInstructorById("u1");
        lenient().doAnswer(invocation -> invocation.getArgument(0)).when(voices).save(any());
        lenient().doAnswer(invocation -> "https://cdn.test/" + invocation.getArgument(0)).when(storage).publicUrl(anyString());
        lenient().doAnswer(invocation -> "https://s3.test/" + invocation.getArgument(0)).when(storage).generatePrivatePresignedUrl(anyString(), anyString());
    }

    /** u1 owns a course and has a plan with AI video minutes. */
    private void studioOwner() {
        lenient().doReturn(List.of("c1")).when(catalogLookup).courseIdsOfInstructor("u1");
        lenient().doReturn(List.of()).when(catalogLookup).activeMembershipsOf("u1");
        lenient().doReturn(Optional.of(60L)).when(features).allowance(eq("u1"), eq(MINUTES), any());
    }

    private void noCourses() {
        lenient().doReturn(List.of()).when(catalogLookup).courseIdsOfInstructor("u1");
        lenient().doReturn(List.of()).when(catalogLookup).activeMembershipsOf("u1");
    }

    private static InstructorVoice voice(InstructorVoiceStatus status, String sampleKey, String previewKey) {
        return InstructorVoice.builder().userId("u1").sampleKey(sampleKey).consentText(CONSENT).status(status)
                .sampleBuildId("sample-1").previewKey(previewKey).createdAt(NOW).updatedAt(NOW).build();
    }

    // allowed (BR-AIC-25)

    @Test
    void anOwnerOnAStudioPlanIsAllowed() {
        studioOwner();

        InstructorVoiceView view = service.get("u1");

        assertThat(view.allowed()).isTrue();
        assertThat(view.status()).isEqualTo("NONE");
        assertThat(view.consentText()).isEqualTo(CONSENT);
        assertThat(view.previewUrl()).isNull();
        assertThat(view.updatedAt()).isNull();
    }

    @Test
    void anOwnerWithoutTheFeatureIsNotAllowed() {
        lenient().doReturn(List.of("c1")).when(catalogLookup).courseIdsOfInstructor("u1");
        lenient().doReturn(List.of()).when(catalogLookup).activeMembershipsOf("u1");
        doReturn(Optional.empty()).when(features).allowance(eq("u1"), eq(MINUTES), any());

        assertThat(service.get("u1").allowed()).isFalse();
    }

    @Test
    void aZeroQuotaIsNotAllowed() {
        lenient().doReturn(List.of("c1")).when(catalogLookup).courseIdsOfInstructor("u1");
        lenient().doReturn(List.of()).when(catalogLookup).activeMembershipsOf("u1");
        doReturn(Optional.of(0L)).when(features).allowance(eq("u1"), eq(MINUTES), any());

        assertThat(service.get("u1").allowed()).isFalse();
    }

    @Test
    void aTeamMemberOfAStudioOwnersCourseIsAllowedWithoutOwningAnything() {
        noCourses();
        doReturn(List.of(CourseInstructorMembershipInfo.builder().courseId("c9").instructorId("u1").role(CourseMembershipRole.EDITOR).build()))
                .when(catalogLookup).activeMembershipsOf("u1");
        doReturn(List.of(CourseInfo.builder().id("c9").instructorId("owner-9").build())).when(catalogLookup).courses(List.of("c9"));
        doReturn(Optional.of(30L)).when(features).allowance(eq("owner-9"), eq(MINUTES), any());

        assertThat(service.get("u1").allowed()).isTrue();
    }

    @Test
    void aMemberOfAFreeOwnersCourseIsNotAllowed() {
        noCourses();
        doReturn(List.of(CourseInstructorMembershipInfo.builder().courseId("c9").instructorId("u1").role(CourseMembershipRole.EDITOR).build()))
                .when(catalogLookup).activeMembershipsOf("u1");
        doReturn(List.of(CourseInfo.builder().id("c9").instructorId("owner-9").build())).when(catalogLookup).courses(List.of("c9"));
        doReturn(Optional.empty()).when(features).allowance(eq("owner-9"), eq(MINUTES), any());

        assertThat(service.get("u1").allowed()).isFalse();
    }

    @Test
    void anInstructorWithNoCourseIsNotAllowed() {
        noCourses();

        assertThat(service.get("u1").allowed()).isFalse();
        verifyNoInteractions(features);
    }

    @Test
    void theConsentSentenceStandsWithoutANameWhenTheUserServiceFails() {
        noCourses();
        doThrow(new UpstreamCallException(false, new RuntimeException("down"))).when(instructors).getInstructorById("u1");

        assertThat(service.get("u1").consentText()).isEqualTo("Tôi đồng ý để Cinx dùng giọng của tôi đọc bài giảng của tôi.");
    }

    @Test
    void aReadyVoiceShowsItsPreviewLinkAndAFailedOneItsError() {
        studioOwner();
        doReturn(Optional.of(voice(InstructorVoiceStatus.READY, PREFIX + "a.wav", PREFIX + "sample-1-preview.wav"))).when(voices).findByUserId("u1");

        InstructorVoiceView ready = service.get("u1");

        assertThat(ready.status()).isEqualTo("READY");
        assertThat(ready.previewUrl()).isEqualTo("https://cdn.test/" + PREFIX + "sample-1-preview.wav");
        assertThat(ready.updatedAt()).isEqualTo(NOW);

        InstructorVoice failed = voice(InstructorVoiceStatus.FAILED, PREFIX + "a.wav", null);
        failed.setError("TTS_FAILED: no model");
        doReturn(Optional.of(failed)).when(voices).findByUserId("u1");

        InstructorVoiceView view = service.get("u1");
        assertThat(view.status()).isEqualTo("FAILED");
        assertThat(view.error()).isEqualTo("TTS_FAILED: no model");
        assertThat(view.previewUrl()).isNull();
    }

    // upload url

    @Test
    void theUploadUrlIsPrivateUnderTheCallersOwnPrefixAndOnlyForWav() {
        studioOwner();

        InstructorVoiceUploadView upload = service.createUploadUrl("u1", "audio/wav");

        assertThat(upload.fileKey()).startsWith(PREFIX).endsWith(".wav");
        assertThat(upload.uploadUrl()).isEqualTo("https://s3.test/" + upload.fileKey());
        verify(storage).generatePrivatePresignedUrl(upload.fileKey(), "audio/wav");
        verify(storage, never()).generatePresignedUrl(anyString(), anyString());
    }

    @Test
    void anyOtherContentTypeIsRefused() {
        for (String type : new String[]{"audio/mpeg", "audio/webm", "audio/x-wav", "AUDIO/WAV", "application/octet-stream", "", null}) {
            assertThatThrownBy(() -> service.createUploadUrl("u1", type)).isInstanceOf(BadRequestException.class);
        }
        verifyNoInteractions(storage);
    }

    @Test
    void theUploadUrlIsRefusedWhenNotAllowed() {
        noCourses();

        assertThatThrownBy(() -> service.createUploadUrl("u1", "audio/wav"))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED));
        verifyNoInteractions(storage);
    }

    // save

    @Test
    void savingQueuesAVoiceSampleBuildWithNoMinutesAndNoBuildRow() {
        studioOwner();

        InstructorVoiceView view = service.save("u1", new SaveInstructorVoiceCommand(PREFIX + "a.wav", 24.5));

        assertThat(view.status()).isEqualTo("PROCESSING");
        assertThat(view.previewUrl()).isNull();
        ArgumentCaptor<InstructorVoice> row = ArgumentCaptor.forClass(InstructorVoice.class);
        verify(voices).save(row.capture());
        assertThat(row.getValue().getSampleKey()).isEqualTo(PREFIX + "a.wav");
        assertThat(row.getValue().getConsentText()).isEqualTo(CONSENT);
        assertThat(row.getValue().getStatus()).isEqualTo(InstructorVoiceStatus.PROCESSING);
        assertThat(row.getValue().getSampleBuildId()).isNotBlank();

        ArgumentCaptor<LessonBuildRequestedEvent> event = ArgumentCaptor.forClass(LessonBuildRequestedEvent.class);
        verify(events).publishLessonBuildRequested(event.capture());
        LessonBuildRequestedEvent sent = event.getValue();
        assertThat(sent.buildId()).isEqualTo(row.getValue().getSampleBuildId());
        assertThat(sent.kind()).isEqualTo("VOICE_SAMPLE");
        assertThat(sent.voice()).isEqualTo("own");
        assertThat(sent.voiceSampleKey()).isEqualTo(PREFIX + "a.wav");
        assertThat(sent.courseId()).isEmpty();
        assertThat(sent.lessonId()).isEmpty();
        assertThat(sent.language()).isEqualTo("vi");
        assertThat(sent.lessonTitle()).isEqualTo("Giọng của tôi");
        assertThat(sent.draftVersion()).isEqualTo(1);
        assertThat(sent.scenes()).hasSize(1);
        assertThat(sent.scenes().get(0).path("id").asText()).isEqualTo("s1");
        assertThat(sent.scenes().get(0).path("kind").asText()).isEqualTo("title");
        assertThat(sent.scenes().get(0).path("heading").asText()).isEqualTo("Giọng của tôi");
        assertThat(sent.scenes().get(0).path("narration").asText()).startsWith("Xin chào, đây là giọng của tôi.");
        assertThat(sent.outputKeys().audio()).isEqualTo(PREFIX + sent.buildId() + "-preview.wav");
        assertThat(sent.outputKeys().video()).isNull();
        assertThat(sent.outputKeys().pdf()).isNull();
        // no minutes held, nothing else touched
        verifyNoInteractions(ledger);
        verify(storage, never()).deleteObjects(any());
    }

    @Test
    void anotherUsersKeyIsRefused() {
        studioOwner();

        for (String key : new String[]{"instructors/u2/voice/a.wav", "instructors/u1/voice-x/a.wav", "courses/c1/a.wav",
                PREFIX + "../../u2/voice/a.wav", PREFIX + "a.mp3", "instructors/u10/voice/a.wav"}) {
            assertThatThrownBy(() -> service.save("u1", new SaveInstructorVoiceCommand(key, 20.0)))
                    .isInstanceOfSatisfying(ForbiddenException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NOT_RESOURCE_OWNER));
        }
        assertThatThrownBy(() -> service.save("u1", new SaveInstructorVoiceCommand(null, 20.0))).isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(voices, events);
    }

    @Test
    void aDurationOutsideFiveToSixtySecondsIsRefused() {
        studioOwner();

        for (Double seconds : new Double[]{null, 0.0, 4.9, 60.1, 300.0, -3.0, Double.NaN}) {
            assertThatThrownBy(() -> service.save("u1", new SaveInstructorVoiceCommand(PREFIX + "a.wav", seconds)))
                    .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        }
        verifyNoInteractions(voices, events);
    }

    @Test
    void theBoundsOfTheRangeAreAccepted() {
        studioOwner();

        service.save("u1", new SaveInstructorVoiceCommand(PREFIX + "a.wav", 5.0));
        service.save("u1", new SaveInstructorVoiceCommand(PREFIX + "b.wav", 60.0));

        verify(events, org.mockito.Mockito.times(2)).publishLessonBuildRequested(any());
    }

    @Test
    void savingIsRefusedWhenNotAllowed() {
        noCourses();

        assertThatThrownBy(() -> service.save("u1", new SaveInstructorVoiceCommand(PREFIX + "a.wav", 20.0)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED));
        verifyNoInteractions(voices, events);
    }

    @Test
    void replacingAVoiceDeletesTheOldRecordingAndPreview() {
        studioOwner();
        doReturn(Optional.of(voice(InstructorVoiceStatus.READY, PREFIX + "old.wav", PREFIX + "sample-0-preview.wav"))).when(voices).findByUserId("u1");

        service.save("u1", new SaveInstructorVoiceCommand(PREFIX + "new.wav", 30.0));

        ArgumentCaptor<Collection<String>> keys = ArgumentCaptor.forClass(Collection.class);
        verify(storage).deleteObjects(keys.capture());
        assertThat(keys.getValue()).containsExactlyInAnyOrder(PREFIX + "old.wav", PREFIX + "sample-0-preview.wav");
    }

    @Test
    void confirmingTheSameRecordingAgainNeverDeletesIt() {
        studioOwner();
        doReturn(Optional.of(voice(InstructorVoiceStatus.FAILED, PREFIX + "a.wav", null))).when(voices).findByUserId("u1");

        service.save("u1", new SaveInstructorVoiceCommand(PREFIX + "a.wav", 30.0));

        verify(storage, never()).deleteObjects(any());
    }

    // delete

    @Test
    void deletingRemovesTheObjectsAndTheRow() {
        doReturn(Optional.of(voice(InstructorVoiceStatus.READY, PREFIX + "a.wav", PREFIX + "sample-1-preview.wav"))).when(voices).findByUserId("u1");

        service.delete("u1");

        verify(voices).deleteByUserId("u1");
        ArgumentCaptor<Collection<String>> keys = ArgumentCaptor.forClass(Collection.class);
        verify(storage).deleteObjects(keys.capture());
        assertThat(keys.getValue()).containsExactlyInAnyOrder(PREFIX + "a.wav", PREFIX + "sample-1-preview.wav");
    }

    @Test
    void deletingAVoiceStillProcessingRemovesJustTheRecording() {
        doReturn(Optional.of(voice(InstructorVoiceStatus.PROCESSING, PREFIX + "a.wav", null))).when(voices).findByUserId("u1");

        service.delete("u1");

        verify(storage).deleteObjects(List.of(PREFIX + "a.wav"));
    }

    @Test
    void deletingWhenThereIsNoVoiceDoesNothing() {
        doReturn(Optional.empty()).when(voices).findByUserId("u1");

        service.delete("u1");

        verify(voices, never()).deleteByUserId(anyString());
        verifyNoInteractions(storage);
    }

    // the key a VIDEO build may use

    @Test
    void onlyAReadyVoiceGivesItsKeyAndItIsLookedUpByTheCallersId() {
        doReturn(Optional.of(voice(InstructorVoiceStatus.READY, PREFIX + "a.wav", PREFIX + "p.wav"))).when(voices).findByUserId("u1");
        doReturn(Optional.of(voice(InstructorVoiceStatus.PROCESSING, PREFIX + "b.wav", null))).when(voices).findByUserId("u3");
        doReturn(Optional.empty()).when(voices).findByUserId("u4");

        assertThat(service.readySampleKey("u1")).contains(PREFIX + "a.wav");
        assertThat(service.readySampleKey("u3")).isEmpty();
        assertThat(service.readySampleKey("u4")).isEmpty();
        verify(voices, never()).findBySampleBuildId(anyString());
    }

    // the worker's answers

    @Test
    void aCompletedPreviewMakesTheVoiceReady() {
        InstructorVoice stored = voice(InstructorVoiceStatus.PROCESSING, PREFIX + "a.wav", null);
        doReturn(Optional.of(stored)).when(voices).findBySampleBuildId("sample-1");

        boolean handled = service.sampleCompleted(new AiBuildCompletedCommand("sample-1",
                List.of(new AiBuildCompletedCommand.File("audio", PREFIX + "sample-1-preview.wav", 99L)), 6.0, "r1"));

        assertThat(handled).isTrue();
        assertThat(stored.getStatus()).isEqualTo(InstructorVoiceStatus.READY);
        assertThat(stored.getPreviewKey()).isEqualTo(PREFIX + "sample-1-preview.wav");
        assertThat(stored.getUpdatedAt()).isEqualTo(NOW);
        verify(voices).save(stored);
    }

    @Test
    void aCompletedPreviewWithoutTheRequestedAudioFails() {
        InstructorVoice stored = voice(InstructorVoiceStatus.PROCESSING, PREFIX + "a.wav", null);
        doReturn(Optional.of(stored)).when(voices).findBySampleBuildId("sample-1");

        boolean handled = service.sampleCompleted(new AiBuildCompletedCommand("sample-1",
                List.of(new AiBuildCompletedCommand.File("audio", "somewhere/else.wav", 99L)), 6.0, "r1"));

        assertThat(handled).isTrue();
        assertThat(stored.getStatus()).isEqualTo(InstructorVoiceStatus.FAILED);
        assertThat(stored.getError()).startsWith("INVALID_RESULT");
        assertThat(stored.getPreviewKey()).isNull();
    }

    @Test
    void aFailedPreviewFailsTheVoiceWithTheWorkersReason() {
        InstructorVoice stored = voice(InstructorVoiceStatus.PROCESSING, PREFIX + "a.wav", null);
        doReturn(Optional.of(stored)).when(voices).findBySampleBuildId("sample-1");

        assertThat(service.sampleFailed("sample-1", "TTS_FAILED", "sample too noisy")).isTrue();

        assertThat(stored.getStatus()).isEqualTo(InstructorVoiceStatus.FAILED);
        assertThat(stored.getError()).isEqualTo("TTS_FAILED: sample too noisy");
        verify(voices).save(stored);
    }

    @Test
    void aResultForAVoiceThatAlreadyEndedIsAcknowledgedAndChangesNothing() {
        InstructorVoice stored = voice(InstructorVoiceStatus.READY, PREFIX + "a.wav", PREFIX + "sample-1-preview.wav");
        doReturn(Optional.of(stored)).when(voices).findBySampleBuildId("sample-1");

        assertThat(service.sampleFailed("sample-1", "TTS_FAILED", "late")).isTrue();
        assertThat(service.sampleCompleted(new AiBuildCompletedCommand("sample-1", List.of(), null, null))).isTrue();

        assertThat(stored.getStatus()).isEqualTo(InstructorVoiceStatus.READY);
        verify(voices, never()).save(any());
    }

    @Test
    void aBuildThatIsNotASampleIsLeftToTheBuildService() {
        doReturn(Optional.empty()).when(voices).findBySampleBuildId("build-9");

        assertThat(service.sampleCompleted(new AiBuildCompletedCommand("build-9", List.of(), null, null))).isFalse();
        assertThat(service.sampleFailed("build-9", "X", "y")).isFalse();
        assertThat(service.sampleFailed(null, "X", "y")).isFalse();
        verify(voices, never()).save(any());
    }
}
