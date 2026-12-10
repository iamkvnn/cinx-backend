package com.cinx.learning.community.application;

import com.cinx.learning.community.application.command.BatchAnswerCommand;
import com.cinx.learning.community.application.query.AnswerView;
import com.cinx.learning.community.domain.AnswerHelpfulMarkRepository;
import com.cinx.learning.community.domain.CourseAnswerRepository;
import com.cinx.learning.community.domain.CourseQuestion;
import com.cinx.learning.community.domain.CourseQuestionRepository;
import com.cinx.learning.instructor.application.IInstructorActivityService;
import com.cinx.learning.instructor.application.InstructorCourseLookup;
import com.cinx.learning.shared.application.LearningAuthorizationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InstructorQnAServiceTest {
    @Mock
    private CourseQuestionRepository questionRepository;
    @Mock
    private CourseAnswerRepository answerRepository;
    @Mock
    private AnswerHelpfulMarkRepository helpfulMarkRepository;
    @Mock
    private ICourseAnswerService answerService;
    @Mock
    private LearningAuthorizationService authorizationService;
    @Mock
    private IInstructorActivityService activityService;
    @Mock
    private InstructorCourseLookup courseLookup;
    @Mock
    private UserSummaryDirectory userClient;

    @InjectMocks
    private InstructorQnAService service;

    @Test
    void answeringTogetherCarriesTheAiLabelToEveryCopy() {
        when(questionRepository.findAllById(List.of("q-1", "q-2"))).thenReturn(List.of(question("q-1"), question("q-2")));
        when(authorizationService.isCourseInstructor("course-1", "instructor-1")).thenReturn(true);
        when(answerService.createAnswers(eq("instructor-1"), any(), any(), any())).thenAnswer(invocation -> {
            List<CourseQuestion> asked = invocation.getArgument(1);
            return asked.stream().map(q -> {
                AnswerView view = new AnswerView();
                view.setId("a-" + q.getId());
                return view;
            }).toList();
        });

        var result = service.answerTogether("instructor-1", new BatchAnswerCommand(List.of("q-1", "q-2"), "Use a cache.", true));

        ArgumentCaptor<List<CourseQuestion>> sent = ArgumentCaptor.forClass(List.class);
        verify(answerService, times(1)).createAnswers(eq("instructor-1"), sent.capture(), eq("Use a cache."), eq(true));
        assertThat(sent.getValue()).extracting(CourseQuestion::getId).containsExactly("q-1", "q-2");
        assertThat(result.results()).extracting(r -> r.answerId()).containsExactly("a-q-1", "a-q-2");
        verify(authorizationService, times(1)).isCourseInstructor("course-1", "instructor-1");
    }

    @Test
    void aQuestionOfACourseTheCallerDoesNotInstructPostsNothing() {
        when(questionRepository.findAllById(List.of("q-1"))).thenReturn(List.of(question("q-1")));
        when(authorizationService.isCourseInstructor("course-1", "stranger")).thenReturn(false);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                service.answerTogether("stranger", new BatchAnswerCommand(List.of("q-1"), "Use a cache.", false)))
                .isInstanceOf(com.cinx.common.exception.NotFoundException.class);
        verify(answerService, org.mockito.Mockito.never()).createAnswers(any(), any(), any(), any());
    }

    @Test
    void pastAnswersCarryTheirHelpfulCountsFromOneQuery() {
        com.cinx.learning.community.domain.CourseAnswer first = new com.cinx.learning.community.domain.CourseAnswer();
        first.setId("a-1");
        first.setQuestionId("q-1");
        com.cinx.learning.community.domain.CourseAnswer second = new com.cinx.learning.community.domain.CourseAnswer();
        second.setId("a-2");
        second.setQuestionId("q-1");
        when(answerRepository.findInstructorAnswersInLesson(eq("lesson-1"), eq("instructor-1"), any())).thenReturn(List.of(first, second));
        when(questionRepository.findAllById(any())).thenReturn(List.of(question("q-1")));
        when(helpfulMarkRepository.countByAnswerIdIn(List.of("a-1", "a-2"))).thenReturn(java.util.Map.of("a-2", 3L));

        var past = service.myAnswersInLesson("instructor-1", "lesson-1");

        assertThat(past).extracting(p -> p.helpfulCount()).containsExactly(0L, 3L);
        verify(helpfulMarkRepository, org.mockito.Mockito.never()).countByAnswerId(any());
    }

    private static CourseQuestion question(String id) {
        CourseQuestion question = new CourseQuestion();
        question.setId(id);
        question.setCourseId("course-1");
        question.setTitle("Why cache?");
        return question;
    }
}
