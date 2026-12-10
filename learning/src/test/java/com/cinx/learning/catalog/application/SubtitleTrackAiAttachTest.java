package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.mapper.SubtitleTrackMapperImpl;
import com.cinx.learning.catalog.domain.SubtitleFormat;
import com.cinx.learning.catalog.domain.SubtitleSource;
import com.cinx.learning.catalog.domain.SubtitleStatus;
import com.cinx.learning.catalog.domain.SubtitleTrack;
import com.cinx.learning.catalog.domain.SubtitleTrackRepository;
import com.cinx.learning.catalog.domain.VideoLesson;
import com.cinx.learning.catalog.domain.VideoLessonRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** BR-AIC-17: the AI build's subtitle is READY and default at once, with no review and no subtitle job. */
class SubtitleTrackAiAttachTest {
    private SubtitleTrackRepository tracks;
    private ObjectStorage storage;
    private TranscriptChanges transcriptChanges;
    private SubtitleTrackService service;

    @BeforeEach
    void setUp() {
        tracks = mock(SubtitleTrackRepository.class);
        VideoLessonRepository videos = mock(VideoLessonRepository.class);
        storage = mock(ObjectStorage.class);
        transcriptChanges = mock(TranscriptChanges.class);
        when(videos.findByLessonId("lesson-1")).thenReturn(Optional.of(new VideoLesson()));
        when(storage.publicUrl("k/subtitles.vtt")).thenReturn("https://cdn.test/k/subtitles.vtt");
        service = new SubtitleTrackService(tracks, videos, new SubtitleTrackMapperImpl(), new SubtitleFileProcessor(), storage,
                mock(ILessonService.class), new ObjectMapper(), transcriptChanges, mock(ICourseAccessService.class),
                Clock.fixed(Instant.parse("2026-11-24T09:00:00Z"), ZoneOffset.UTC),
                org.springframework.transaction.support.TransactionOperations.withoutTransaction());
    }

    @Test
    void theTrackIsReadyDefaultAndAiGeneratedAndAnnouncedToTheTranscriptIndex() {
        when(tracks.findByVideoLessonLessonIdAndLanguageCode("lesson-1", "vi")).thenReturn(Optional.empty());

        service.attachAiTrack("lesson-1", "vi", "k/subtitles.vtt", 300L);

        ArgumentCaptor<SubtitleTrack> saved = ArgumentCaptor.forClass(SubtitleTrack.class);
        verify(tracks).save(saved.capture());
        SubtitleTrack track = saved.getValue();
        assertThat(track.getStatus()).isEqualTo(SubtitleStatus.READY);
        assertThat(track.isVisibleToLearners()).isTrue();
        assertThat(track.getSource()).isEqualTo(SubtitleSource.AI_GENERATED);
        assertThat(track.getIsDefault()).isTrue();
        assertThat(track.getFormat()).isEqualTo(SubtitleFormat.VTT);
        assertThat(track.getFileKey()).isEqualTo("k/subtitles.vtt");
        assertThat(track.getFileUrl()).isEqualTo("https://cdn.test/k/subtitles.vtt");
        assertThat(track.getFileSize()).isEqualTo(300);
        assertThat(track.getVideoLessonId()).isEqualTo("lesson-1");
        verify(transcriptChanges).trackChanged("lesson-1");
    }

    @Test
    void anExistingTrackOfTheSameLanguageIsReplacedAndOtherDefaultsStepDown() {
        SubtitleTrack existing = new SubtitleTrack();
        existing.setId("track-1");
        existing.setLanguageCode("vi");
        existing.setStatus(SubtitleStatus.REVIEW_REQUIRED);
        existing.setSource(SubtitleSource.AI_GENERATED);
        SubtitleTrack otherDefault = new SubtitleTrack();
        otherDefault.setId("track-2");
        otherDefault.setIsDefault(true);
        when(tracks.findByVideoLessonLessonIdAndLanguageCode("lesson-1", "vi")).thenReturn(Optional.of(existing));
        when(tracks.findByVideoLessonLessonIdAndIsDefaultTrue("lesson-1")).thenReturn(List.of(existing, otherDefault));

        service.attachAiTrack("lesson-1", "vi", "k/subtitles.vtt", 300L);

        assertThat(existing.getStatus()).isEqualTo(SubtitleStatus.READY);
        assertThat(otherDefault.getIsDefault()).isFalse();
        verify(tracks).save(existing);
    }
}
