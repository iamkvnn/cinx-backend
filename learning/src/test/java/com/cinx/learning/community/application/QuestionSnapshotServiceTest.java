package com.cinx.learning.community.application;

import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.community.application.query.QuestionSnapshot;
import com.cinx.learning.community.domain.CourseAnswer;
import com.cinx.learning.community.domain.CourseAnswerRepository;
import com.cinx.learning.community.domain.CourseQuestion;
import com.cinx.learning.community.domain.CourseQuestionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;

@ExtendWith(MockitoExtension.class)
class QuestionSnapshotServiceTest {
    @Mock
    private CourseQuestionRepository questions;
    @Mock
    private CourseAnswerRepository answers;
    @Mock
    private CatalogLookup catalogLookup;
    @InjectMocks
    private QuestionSnapshotService service;

    private void question() {
        CourseQuestion question = new CourseQuestion();
        question.setId("q1");
        question.setCourseId("c1");
        question.setLessonId("l1");
        question.setUserId("learner-1");
        question.setTitle("Bảng trung gian có cần khoá chính?");
        question.setContent("Em thấy có bạn dùng khoá ghép.");
        doReturn(Optional.of(question)).when(questions).findById("q1");
        doReturn(Optional.of(CourseInfo.builder().id("c1").instructorId("owner-1").build())).when(catalogLookup).course("c1");
    }

    private static CourseAnswer answer(boolean byInstructor) {
        CourseAnswer answer = new CourseAnswer();
        answer.setIsInstructorAnswer(byInstructor);
        return answer;
    }

    @Test
    void aQuestionOnlyLearnersAnsweredStillWantsADraft() {
        question();
        doReturn(List.of(answer(false), answer(false))).when(answers).findByQuestionId("q1");

        QuestionSnapshot snapshot = service.snapshot("q1");

        assertThat(snapshot.instructorAnswered()).isFalse();
        assertThat(snapshot.answersCount()).isEqualTo(2);
        assertThat(snapshot.ownerId()).isEqualTo("owner-1");
    }

    @Test
    void anInstructorAnswerMarksTheQuestionAnswered() {
        question();
        doReturn(List.of(answer(false), answer(true))).when(answers).findByQuestionId("q1");

        assertThat(service.snapshot("q1").instructorAnswered()).isTrue();
    }

    @Test
    void theAskerIsLeftOut() {
        question();
        doReturn(List.of()).when(answers).findByQuestionId("q1");

        assertThat(service.snapshot("q1").toString()).doesNotContain("learner-1");
    }

    @Test
    void anUnknownQuestionIsNotFound() {
        doReturn(Optional.empty()).when(questions).findById("q9");

        assertThatThrownBy(() -> service.snapshot("q9")).isInstanceOf(NotFoundException.class);
    }
}
