package com.cinx.learning.catalog.application;

import com.cinx.common.exception.ConflictException;
import com.cinx.learning.catalog.application.command.UpdateArticleLessonCommand;
import com.cinx.learning.catalog.application.command.UpdateVideoLessonCommand;
import com.cinx.learning.catalog.application.mapper.ArticleMapper;
import com.cinx.learning.catalog.application.mapper.VideoLessonMapper;
import com.cinx.learning.catalog.domain.ArticleLesson;
import com.cinx.learning.catalog.domain.ArticleLessonRepository;
import com.cinx.learning.catalog.domain.SubtitleTrackRepository;
import com.cinx.learning.catalog.domain.VideoLesson;
import com.cinx.learning.catalog.domain.VideoLessonRepository;
import com.cinx.learning.catalog.domain.VideoQuestionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** BR-AIC-10: the AI label is set by attaching a build and cleared by the instructor's own upload. */
class AiAssistedLessonMediaTest {
    private VideoLessonRepository videoRepository;
    private ISubtitleJobService subtitleJobs;
    private VideoService videoService;
    private ArticleLessonRepository articleRepository;
    private ArticleService articleService;

    @BeforeEach
    void setUp() {
        videoRepository = mock(VideoLessonRepository.class);
        subtitleJobs = mock(ISubtitleJobService.class);
        videoService = new VideoService(videoRepository, mock(VideoLessonMapper.class), mock(VideoQuestionRepository.class),
                mock(SubtitleTrackRepository.class), mock(ILessonService.class), mock(ICourseAccessService.class), subtitleJobs);
        ReflectionTestUtils.setField(videoService, "cdnUrl", "https://cdn.test");
        articleRepository = mock(ArticleLessonRepository.class);
        articleService = new ArticleService(articleRepository, mock(ArticleMapper.class), mock(ILessonService.class));
        ReflectionTestUtils.setField(articleService, "cdnUrl", "https://cdn.test");
    }

    @Test
    void attachingAnAiVideoLabelsTheLessonAndStartsNoSubtitleJob() {
        when(videoRepository.findByLessonId("lesson-1")).thenReturn(Optional.empty());

        videoService.attachAiVideo("lesson-1", "courses/c1/ai/lesson.mp4", "Vòng lặp.mp4", "video/mp4", 5000L, 96, false);

        org.mockito.ArgumentCaptor<VideoLesson> saved = org.mockito.ArgumentCaptor.forClass(VideoLesson.class);
        verify(videoRepository).save(saved.capture());
        assertThat(saved.getValue().isAiAssisted()).isTrue();
        assertThat(saved.getValue().getLessonId()).isEqualTo("lesson-1");
        assertThat(saved.getValue().getVideoUrl()).isEqualTo("https://cdn.test/courses/c1/ai/lesson.mp4");
        assertThat(saved.getValue().getDuration()).isEqualTo(96);
        // a new fileKey would start the automatic subtitle job and spend subtitle minutes: this path must not
        verifyNoInteractions(subtitleJobs);
    }

    @Test
    void anAiVideoNeverSilentlyReplacesAnExistingVideo() {
        when(videoRepository.findByLessonId("lesson-1")).thenReturn(Optional.of(VideoLesson.builder().lessonId("lesson-1").fileKey("old.mp4").build()));

        assertThatThrownBy(() -> videoService.attachAiVideo("lesson-1", "new.mp4", "a.mp4", "video/mp4", 1L, 10, false))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getMessage()).isEqualTo("LESSON_HAS_FILE"));
        verify(videoRepository, never()).save(any());

        videoService.attachAiVideo("lesson-1", "new.mp4", "a.mp4", "video/mp4", 1L, 10, true);
        verify(videoRepository).save(any());
        verifyNoInteractions(subtitleJobs);
    }

    @Test
    void theInstructorsOwnVideoUploadClearsTheLabel() {
        VideoLesson existing = VideoLesson.builder().lessonId("lesson-1").fileKey("ai.mp4").aiAssisted(true).build();
        when(videoRepository.findByLessonId("lesson-1")).thenReturn(Optional.of(existing));
        UpdateVideoLessonCommand own = new UpdateVideoLessonCommand();
        own.setFileKey("mine.mp4");

        videoService.updateVideo("instructor-1", "c1", "lesson-1", own);

        assertThat(existing.isAiAssisted()).isFalse();
    }

    @Test
    void editingAVideosOtherFieldsKeepsTheLabel() {
        VideoLesson existing = VideoLesson.builder().lessonId("lesson-1").fileKey("ai.mp4").aiAssisted(true).build();
        when(videoRepository.findByLessonId("lesson-1")).thenReturn(Optional.of(existing));
        UpdateVideoLessonCommand sameFile = new UpdateVideoLessonCommand();
        sameFile.setFileKey("ai.mp4");
        sameFile.setDuration(100);

        videoService.updateVideo("instructor-1", "c1", "lesson-1", sameFile);

        assertThat(existing.isAiAssisted()).isTrue();
    }

    @Test
    void attachingAnAiPdfLabelsTheArticle() {
        when(articleRepository.findByLessonId("lesson-1")).thenReturn(Optional.empty());

        articleService.attachAiFile("lesson-1", "courses/c1/ai/lesson.pdf", "Bài.pdf", "application/pdf", 900L, false);

        org.mockito.ArgumentCaptor<ArticleLesson> saved = org.mockito.ArgumentCaptor.forClass(ArticleLesson.class);
        verify(articleRepository).save(saved.capture());
        assertThat(saved.getValue().isAiAssisted()).isTrue();
        assertThat(saved.getValue().getArticleUrl()).isEqualTo("https://cdn.test/courses/c1/ai/lesson.pdf");
    }

    @Test
    void anArticleWithAFileAsksBeforeTheAiPdfReplacesIt() {
        when(articleRepository.findByLessonId("lesson-1")).thenReturn(Optional.of(ArticleLesson.builder().lessonId("lesson-1").fileKey("old.pdf").build()));

        assertThatThrownBy(() -> articleService.attachAiFile("lesson-1", "new.pdf", "a.pdf", "application/pdf", 1L, false))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getMessage()).isEqualTo("LESSON_HAS_FILE"));
        verify(articleRepository, never()).save(any());
    }

    @Test
    void theInstructorsOwnPdfUploadClearsTheLabel() {
        ArticleLesson existing = ArticleLesson.builder().lessonId("lesson-1").fileKey("ai.pdf").aiAssisted(true).build();
        when(articleRepository.findByLessonId("lesson-1")).thenReturn(Optional.of(existing));
        UpdateArticleLessonCommand own = new UpdateArticleLessonCommand();
        own.setFileKey("mine.pdf");
        own.setFileType("application/pdf");

        articleService.updateArticle("instructor-1", "c1", "lesson-1", own);

        assertThat(existing.isAiAssisted()).isFalse();
    }
}
