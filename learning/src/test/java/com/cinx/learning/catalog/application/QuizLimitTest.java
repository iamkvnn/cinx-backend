package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.command.UpdateQuizLessonCommand;
import com.cinx.learning.catalog.application.mapper.QuizMapperImpl;
import com.cinx.learning.catalog.domain.QuizLesson;
import com.cinx.learning.catalog.domain.QuizLessonRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class QuizLimitTest {
    @Test
    void omissionKeepsLimitsAndZeroClearsThem() {
        var repo = mock(QuizLessonRepository.class);
        var service = new QuizService(repo, null, null, mock(ILessonService.class), null, new QuizMapperImpl(), null, null);
        var quiz = new QuizLesson();
        quiz.setMaxAttempt(3);
        quiz.setDuration(30);
        when(repo.findByLessonId("lesson")).thenReturn(Optional.of(quiz));
        var command = new UpdateQuizLessonCommand();
        service.updateQuiz("teacher", "course", "lesson", command);
        assertThat(quiz.getMaxAttempt()).isEqualTo(3);
        assertThat(quiz.getDuration()).isEqualTo(30);
        command.setMaxAttempt(0);
        command.setDuration(0);
        service.updateQuiz("teacher", "course", "lesson", command);
        assertThat(quiz.getMaxAttempt()).isNull();
        assertThat(quiz.getDuration()).isNull();
    }
}
