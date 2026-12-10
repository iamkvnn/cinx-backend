package com.cinx.learning.catalog.application;

import com.cinx.common.exception.AlreadyExistException;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.command.CreateSubtitleTrackCommand;
import com.cinx.learning.catalog.application.command.UpdateSubtitleContentCommand;
import com.cinx.learning.catalog.application.command.UpdateSubtitleTrackCommand;
import com.cinx.learning.catalog.application.mapper.SubtitleTrackMapperImpl;
import com.cinx.learning.catalog.application.query.SubtitleTrackView;
import com.cinx.learning.catalog.domain.SubtitleTrack;
import com.cinx.learning.catalog.domain.SubtitleTrackRepository;
import com.cinx.learning.catalog.domain.VideoLesson;
import com.cinx.learning.catalog.domain.VideoLessonRepository;
import com.cinx.learning.catalog.domain.SubtitleSource;
import com.cinx.learning.catalog.domain.SubtitleStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SubtitleTrackWriteTest {
    private static final String VTT = "WEBVTT\n\n00:00:00.000 --> 00:00:02.000\nHello\n";

    @Mock
    private SubtitleTrackRepository tracks;
    @Mock
    private VideoLessonRepository videos;
    @Mock
    private ObjectStorage storage;
    @Mock
    private ILessonService lessonService;
    @Mock
    private TranscriptChanges transcripts;
    @Mock
    private ICourseAccessService courseAccess;

    private SubtitleTrackService service;

    @BeforeEach
    void setUp() {
        service = new SubtitleTrackService(tracks, videos, new SubtitleTrackMapperImpl(), new SubtitleFileProcessor(), storage,
                lessonService, new ObjectMapper(), transcripts, courseAccess,
                Clock.fixed(Instant.parse("2026-10-13T09:30:00Z"), ZoneOffset.UTC), TransactionOperations.withoutTransaction());
        VideoLesson video = new VideoLesson();
        video.setLessonId("l1");
        when(videos.findByLessonId("l1")).thenReturn(Optional.of(video));
        when(tracks.save(any())).thenAnswer(call -> call.getArgument(0));
        when(storage.readTextObject(anyString())).thenReturn(VTT);
        when(storage.publicUrl(anyString())).thenAnswer(call -> "https://cdn/" + call.getArgument(0));
    }

    @Test
    void thePresignedUploadKeyCarriesTheLessonAndLanguage() {
        when(storage.generatePresignedUrl(anyString(), anyString())).thenReturn("https://put");

        var url = service.getSubtitlePresignedUrl("u", "c", "l1", "dir/my.vtt", "text/vtt", "VI");

        assertThat(url.getPresignedUrl()).isEqualTo("https://put");
        assertThat(url.getFileKey()).startsWith("courses/subtitles/uploads/l1/vi/").endsWith("-dir-my.vtt");
    }

    @Test
    void theFirstTrackOfALessonBecomesTheDefault() {
        SubtitleTrackView created = service.createSubtitle("u", "c", "l1", create("vi", null));

        assertThat(created.displayName()).isEqualTo("Vietnamese");
        assertThat(created.status()).isEqualTo(SubtitleStatus.READY);
        assertThat(created.source()).isEqualTo(SubtitleSource.MANUAL);
        assertThat(created.isDefault()).isTrue();
        assertThat(created.fileKey()).startsWith("courses/subtitles/l1/vi/").endsWith(".vtt");
        verify(transcripts).trackChanged("l1");
    }

    @Test
    void aNewDefaultDemotesTheOldOne() {
        SubtitleTrack old = track("old", true);
        when(tracks.findByVideoLessonLessonIdAndIsDefaultTrue("l1")).thenReturn(List.of(old));
        when(tracks.countByVideoLessonLessonId("l1")).thenReturn(1L);

        service.createSubtitle("u", "c", "l1", create("en", true));

        assertThat(old.getIsDefault()).isFalse();
        verify(tracks).saveAll(List.of(old));
    }

    @Test
    void oneLanguageHasOneTrack() {
        when(tracks.findByVideoLessonLessonIdAndLanguageCode("l1", "vi")).thenReturn(Optional.of(track("t", false)));

        assertThatThrownBy(() -> service.createSubtitle("u", "c", "l1", create("vi", null)))
                .isInstanceOf(AlreadyExistException.class);
        verify(tracks, never()).save(any());
    }

    @Test
    void anAiResultReplacesTheTrackOfThatLanguageAndBecomesDefault() {
        SubtitleTrack existing = track("t", false);
        existing.setWordConfidenceFileKey("old.json");
        when(tracks.findByVideoLessonLessonIdAndLanguageCode("l1", "vi")).thenReturn(Optional.of(existing));

        service.attachAiTrack("l1", "vi", "ai/key.vtt", null);

        assertThat(existing.getDisplayName()).isEqualTo("Tiếng Việt");
        assertThat(existing.getFileUrl()).isEqualTo("https://cdn/ai/key.vtt");
        assertThat(existing.getFileSize()).isEqualTo(VTT.length());
        assertThat(existing.getWordConfidenceFileKey()).isNull();
        assertThat(existing.getSource()).isEqualTo(SubtitleSource.AI_GENERATED);
        assertThat(existing.getIsDefault()).isTrue();

        service.attachAiTrack("l1", "en", "ai/en.vtt", 7L);
        service.attachAiTrack("l1", "fr", "ai/fr.vtt", 7L);
        ArgumentCaptor<SubtitleTrack> saved = ArgumentCaptor.forClass(SubtitleTrack.class);
        verify(tracks, org.mockito.Mockito.times(3)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(SubtitleTrack::getDisplayName).containsExactly("Tiếng Việt", "English", "fr");
    }

    @Test
    void renamingLeavesTheTranscriptAloneAndTheOnlyTrackStaysDefault() {
        SubtitleTrack only = track("t", true);
        when(tracks.findByIdAndVideoLessonLessonId("t", "l1")).thenReturn(Optional.of(only));
        when(tracks.countByVideoLessonLessonId("l1")).thenReturn(1L);

        service.updateSubtitle("u", "c", "l1", "t", new UpdateSubtitleTrackCommand("New", null, null, null, null, false));

        assertThat(only.getIsDefault()).isTrue();
        verify(transcripts, never()).trackChanged(anyString());
    }

    @Test
    void droppingTheDefaultFlagPromotesAnotherTrack() {
        SubtitleTrack current = track("t", true);
        SubtitleTrack next = track("n", false);
        when(tracks.findByIdAndVideoLessonLessonId("t", "l1")).thenReturn(Optional.of(current));
        when(tracks.findByVideoLessonLessonIdOrderByIsDefaultDescLanguageCodeAsc("l1")).thenReturn(List.of(current, next));
        when(tracks.countByVideoLessonLessonId("l1")).thenReturn(2L);

        service.updateSubtitle("u", "c", "l1", "t", new UpdateSubtitleTrackCommand(null, null, null, null, null, false));

        assertThat(next.getIsDefault()).isTrue();
        assertThat(current.getIsDefault()).isFalse();
    }

    @Test
    void replacingTheFileNeedsAllFileFieldsAndMarksTheTrackManual() {
        SubtitleTrack track = track("t", false);
        track.setSource(SubtitleSource.AI_GENERATED);
        track.setWordConfidenceFileKey("w.json");
        when(tracks.findByIdAndVideoLessonLessonId("t", "l1")).thenReturn(Optional.of(track));
        when(tracks.findByVideoLessonLessonIdAndIsDefaultTrue("l1")).thenReturn(List.of(track("other", true)));

        assertCode(() -> service.updateSubtitle("u", "c", "l1", "t",
                new UpdateSubtitleTrackCommand(null, "k", null, null, null, null)), ErrorCode.SUBTITLE_FILE_INVALID);
        assertCode(() -> service.updateSubtitle("u", "c", "l1", "t",
                new UpdateSubtitleTrackCommand(" ", "k", "a.vtt", "text/vtt", 10L, null)), ErrorCode.SUBTITLE_INVALID);

        service.updateSubtitle("u", "c", "l1", "t", new UpdateSubtitleTrackCommand(null, "k", "a.vtt", "text/vtt", 10L, null));

        assertThat(track.getSource()).isEqualTo(SubtitleSource.MANUAL);
        assertThat(track.getOriginalFileKey()).isEqualTo("k");
        assertThat(track.getWordConfidenceFileKey()).isNull();
        verify(transcripts).trackChanged("l1");
    }

    @Test
    void editingContentStoresANewFileAndTrimsTheNewName() {
        SubtitleTrack track = track("t", true);
        track.setStatus(SubtitleStatus.FAILED);
        track.setFileKey("old.vtt");
        when(tracks.findByIdAndVideoLessonLessonId("t", "l1")).thenReturn(Optional.of(track));

        service.updateSubtitleContent("u", "c", "l1", "t", new UpdateSubtitleContentCommand(VTT, "  Edited "));

        assertThat(track.getOriginalFileKey()).isEqualTo("old.vtt");
        assertThat(track.getFileKey()).endsWith("-edited.vtt");
        assertThat(track.getDisplayName()).isEqualTo("Edited");
        assertThat(track.getStatus()).isEqualTo(SubtitleStatus.READY);
        verify(storage).uploadTextFile(org.mockito.ArgumentMatchers.eq(track.getFileKey()), anyString(), anyString());
    }

    @Test
    void deletingTheDefaultPromotesTheNextTrack() {
        SubtitleTrack gone = track("t", true);
        SubtitleTrack next = track("n", false);
        when(tracks.findByIdAndVideoLessonLessonId("t", "l1")).thenReturn(Optional.of(gone));
        when(tracks.findByVideoLessonLessonIdOrderByIsDefaultDescLanguageCodeAsc("l1")).thenReturn(List.of(next));

        service.deleteSubtitle("u", "c", "l1", "t");

        verify(tracks).delete(gone);
        assertThat(next.getIsDefault()).isTrue();
        verify(transcripts).trackChanged("l1");
        assertThatThrownBy(() -> service.deleteSubtitle("u", "c", "l1", "missing")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void wordConfidenceIsReadFromItsFileAndReportsBrokenOrMissingFiles() {
        SubtitleTrack track = track("t", true);
        when(tracks.findByIdAndVideoLessonLessonId("t", "l1")).thenReturn(Optional.of(track));

        assertThatThrownBy(() -> service.getSubtitleWordConfidence("u", "c", "l1", "t")).isInstanceOf(NotFoundException.class);
        track.setWordConfidenceFileKey("w.json");
        when(storage.readTextObject("w.json")).thenReturn("[]");
        assertThat(service.getSubtitleWordConfidence("u", "c", "l1", "t").words()).isEmpty();
        when(storage.readTextObject("w.json")).thenReturn("{broken");
        assertCode(() -> service.getSubtitleWordConfidence("u", "c", "l1", "t"), ErrorCode.SUBTITLE_FILE_INVALID);
        when(storage.readTextObject("w.json")).thenThrow(new IllegalStateException("s3"));
        assertThatThrownBy(() -> service.getSubtitleWordConfidence("u", "c", "l1", "t")).isInstanceOf(NotFoundException.class);
    }

    private static CreateSubtitleTrackCommand create(String language, Boolean isDefault) {
        return new CreateSubtitleTrackCommand(language, " Vietnamese ", "up/key", " a.vtt ", "text/vtt", 20L, isDefault);
    }

    private static SubtitleTrack track(String id, boolean isDefault) {
        SubtitleTrack track = new SubtitleTrack();
        track.setId(id);
        track.setLanguageCode("vi");
        track.setStatus(SubtitleStatus.READY);
        track.setSource(SubtitleSource.MANUAL);
        track.setIsDefault(isDefault);
        return track;
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOf(BadRequestException.class).extracting("errorCode").isEqualTo(code);
    }
}
