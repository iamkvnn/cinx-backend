package com.cinx.learning.community.application;

import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.community.application.command.CreateAnswerCommand;
import com.cinx.learning.community.application.command.CreateQnAReportCommand;
import com.cinx.learning.community.application.command.CreateQuestionCommand;
import com.cinx.learning.community.application.mapper.CourseQnAMapper;
import com.cinx.learning.community.application.query.AnswerView;
import com.cinx.learning.community.domain.AnswerHelpfulMark;
import com.cinx.learning.community.domain.AnswerHelpfulMarkRepository;
import com.cinx.learning.community.domain.AnswerUpvoteRepository;
import com.cinx.learning.community.domain.CourseAnswer;
import com.cinx.learning.community.domain.CourseAnswerRepository;
import com.cinx.learning.community.domain.CourseQuestion;
import com.cinx.learning.community.domain.CourseQuestionRepository;
import com.cinx.learning.community.domain.QuestionUpvoteRepository;
import com.cinx.learning.community.domain.ReportRepository;
import com.cinx.learning.shared.application.LearningAuthorizationService;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CourseQnAServiceTest {
    @Mock
    private CourseQuestionRepository questionRepository;
    @Mock
    private CourseAnswerRepository answerRepository;
    @Mock
    private QuestionUpvoteRepository questionUpvoteRepository;
    @Mock
    private AnswerUpvoteRepository answerUpvoteRepository;
    @Mock
    private AnswerHelpfulMarkRepository answerHelpfulMarkRepository;
    @Mock
    private ReportRepository reportRepository;
    @Mock
    private CourseQnAMapper mapper;
    @Mock
    private UserSummaryDirectory userClient;
    @Mock
    private LearningAuthorizationService authorizationService;
    @Mock
    private CourseQnAEvents eventPublisher;

    private CourseQuestionService questions;
    private CourseAnswerService answers;

    @BeforeEach
    void setUp() {
        QnAViews views = new QnAViews(questionUpvoteRepository, answerUpvoteRepository, answerRepository,
                answerHelpfulMarkRepository, mapper, userClient);
        AnswerRemoval removal = new AnswerRemoval(answerRepository, answerUpvoteRepository, answerHelpfulMarkRepository,
                reportRepository);
        questions = new CourseQuestionService(questionRepository, questionUpvoteRepository, reportRepository, mapper,
                authorizationService, eventPublisher, views, removal);
        answers = new CourseAnswerService(questionRepository, answerRepository, answerUpvoteRepository,
                answerHelpfulMarkRepository, reportRepository, mapper, authorizationService, eventPublisher, views, removal);
    }

    @Test
    void markAnswerHelpfulStoresOnlyOneMarkForTheCurrentUser() {
        CourseAnswer answer = answer("answer-1", null);
        when(answerRepository.findById("answer-1")).thenReturn(Optional.of(answer));
        participates("user-1");
        when(answerHelpfulMarkRepository.existsByAnswerIdAndUserId("answer-1", "user-1"))
                .thenReturn(false, true);

        answers.markAnswerHelpful("user-1", "answer-1");
        answers.markAnswerHelpful("user-1", "answer-1");

        ArgumentCaptor<AnswerHelpfulMark> captor = ArgumentCaptor.forClass(AnswerHelpfulMark.class);
        verify(answerHelpfulMarkRepository).save(captor.capture());
        assertThat(captor.getValue().getAnswerId()).isEqualTo("answer-1");
        assertThat(captor.getValue().getUserId()).isEqualTo("user-1");
    }

    @Test
    void markAnswerHelpfulKeepsDifferentUsersIndependent() {
        CourseAnswer answer = answer("answer-1", null);
        when(answerRepository.findById("answer-1")).thenReturn(Optional.of(answer));
        participates("user-1");
        participates("user-2");
        when(answerHelpfulMarkRepository.existsByAnswerIdAndUserId(any(), any())).thenReturn(false);

        answers.markAnswerHelpful("user-1", "answer-1");
        answers.markAnswerHelpful("user-2", "answer-1");

        verify(answerHelpfulMarkRepository, org.mockito.Mockito.times(2)).save(any(AnswerHelpfulMark.class));
    }

    @Test
    void markAnswerHelpfulRejectsUnknownAnswer() {
        when(answerRepository.findById("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> answers.markAnswerHelpful("user-1", "missing"))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("Answer not found");
        verify(answerHelpfulMarkRepository, never()).save(any());
    }

    @Test
    void unmarkAnswerHelpfulIsIdempotentAndScopedToCurrentUser() {
        when(answerRepository.findById("answer-1")).thenReturn(Optional.of(answer("answer-1", null)));
        participates("user-1");

        answers.unmarkAnswerHelpful("user-1", "answer-1");
        answers.unmarkAnswerHelpful("user-1", "answer-1");

        verify(answerHelpfulMarkRepository, org.mockito.Mockito.times(2))
                .deleteByAnswerIdAndUserId("answer-1", "user-1");
    }

    @Test
    void answerListExposesHelpfulFlagOnlyForTheCurrentUserAndLoadsMarksInBatch() {
        CourseAnswer answer = answer("answer-1", null);
        AnswerView dto = new AnswerView();
        participates("user-1");
        when(answerRepository.findByQuestionIdAndParentAnswerIdIsNullOrderByCreatedAtAsc(eq("question-1"), any(PageQuery.class)))
                .thenReturn(new PageResult<>(List.of(answer), 1, 10, 1));
        when(answerHelpfulMarkRepository.findAnswerIdsByUserIdAndAnswerIdIn("user-1", List.of("answer-1")))
                .thenReturn(List.of("answer-1"));
        when(mapper.toDto(answer)).thenReturn(dto);
        when(answerUpvoteRepository.findAnswerIdsByUserIdAndAnswerIdIn("user-1", List.of("answer-1"))).thenReturn(List.of());
        when(answerRepository.countByParentAnswerIdIn(List.of("answer-1"))).thenReturn(java.util.Map.of());

        PageResult<AnswerView> result = answers.getAnswersForQuestion("question-1", "user-1", 1, 10, null);

        assertThat(result.content()).singleElement()
                .extracting(AnswerView::getMarkedHelpfulByCurrentUser)
                .isEqualTo(true);
        verify(answerHelpfulMarkRepository).findAnswerIdsByUserIdAndAnswerIdIn("user-1", List.of("answer-1"));
    }

    @Test
    void replyListExposesHelpfulFlagForTheCurrentUser() {
        CourseAnswer reply = answer("reply-1", "answer-1");
        AnswerView dto = new AnswerView();
        when(answerRepository.findById("answer-1")).thenReturn(Optional.of(answer("answer-1", null)));
        participates("user-1");
        when(answerRepository.findByParentAnswerIdOrderByCreatedAtAsc(eq("answer-1"), any(PageQuery.class)))
                .thenReturn(new PageResult<>(List.of(reply), 1, 10, 1));
        when(answerHelpfulMarkRepository.findAnswerIdsByUserIdAndAnswerIdIn("user-1", List.of("reply-1")))
                .thenReturn(List.of("reply-1"));
        when(mapper.toDto(reply)).thenReturn(dto);
        when(answerUpvoteRepository.findAnswerIdsByUserIdAndAnswerIdIn("user-1", List.of("reply-1"))).thenReturn(List.of());
        when(answerRepository.countByParentAnswerIdIn(List.of("reply-1"))).thenReturn(java.util.Map.of());

        PageResult<AnswerView> result = answers.getReplies("answer-1", "user-1", 1, 10, null);

        assertThat(result.content()).singleElement()
                .extracting(AnswerView::getMarkedHelpfulByCurrentUser)
                .isEqualTo(true);
    }

    @Test
    void deletingAnswerTreeRemovesHelpfulMarksForAnswerAndReplies() {
        CourseAnswer answer = answer("answer-1", null);
        CourseAnswer reply = answer("reply-1", "answer-1");
        when(answerRepository.findById("answer-1")).thenReturn(Optional.of(answer));
        when(answerRepository.findByParentAnswerIdIn(List.of("answer-1"))).thenReturn(List.of(reply));
        when(answerRepository.findByParentAnswerIdIn(List.of("reply-1"))).thenReturn(List.of());

        answers.deleteAnswerByAdmin("answer-1");

        verify(answerHelpfulMarkRepository).deleteByAnswerIdIn(List.of("answer-1", "reply-1"));
        verify(answerUpvoteRepository).deleteByAnswerIdIn(List.of("answer-1", "reply-1"));
        verify(reportRepository).deleteByRefIdInAndType(List.of("answer-1", "reply-1"), com.cinx.learning.community.domain.ReportType.ANSWER);
    }

    @Test
    void deletingQuestionRemovesHelpfulMarksForAllItsAnswers() {
        CourseQuestion question = new CourseQuestion();
        question.setId("question-1");
        CourseAnswer answer = answer("answer-1", null);
        when(questionRepository.findById("question-1")).thenReturn(Optional.of(question));
        when(answerRepository.findByQuestionId("question-1")).thenReturn(List.of(answer));

        questions.deleteQuestionByAdmin("question-1");

        verify(answerHelpfulMarkRepository).deleteByAnswerIdIn(List.of("answer-1"));
    }

    @Test
    void createAnswerKeepsTheAiLabelOnlyWhenDeclared() {
        CourseQuestion question = new CourseQuestion();
        question.setId("question-1");
        question.setCourseId("course-1");
        question.setUserId("learner-1");
        when(questionRepository.findById("question-1")).thenReturn(Optional.of(question));
        when(authorizationService.canParticipateInCourse("instructor-1", "course-1")).thenReturn(true);
        when(authorizationService.isCourseInstructor("course-1", "instructor-1")).thenReturn(true);
        when(mapper.toModel(any(CreateAnswerCommand.class))).thenAnswer(invocation -> new CourseAnswer());
        when(answerRepository.save(any(CourseAnswer.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(mapper.toDto(any(CourseAnswer.class))).thenAnswer(invocation -> new AnswerView());
        CreateAnswerCommand declared = new CreateAnswerCommand();
        declared.setContent("Use a cache.");
        declared.setAiAssisted(true);
        CreateAnswerCommand undeclared = new CreateAnswerCommand();
        undeclared.setContent("Use a cache.");

        answers.createAnswer("instructor-1", "question-1", declared);
        answers.createAnswer("instructor-1", "question-1", undeclared);

        ArgumentCaptor<CourseAnswer> saved = ArgumentCaptor.forClass(CourseAnswer.class);
        verify(answerRepository, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(CourseAnswer::getAiAssisted).containsExactly(true, false);
    }

    @Test
    void answeringSeveralQuestionsChecksTheCourseAndTheAuthorsOnce() {
        CourseQuestion first = new CourseQuestion();
        first.setId("q-1");
        first.setCourseId("course-1");
        CourseQuestion second = new CourseQuestion();
        second.setId("q-2");
        second.setCourseId("course-1");
        when(authorizationService.canParticipateInCourse("instructor-1", "course-1")).thenReturn(true);
        when(authorizationService.isCourseInstructor("course-1", "instructor-1")).thenReturn(true);
        when(mapper.toModel(any(CreateAnswerCommand.class))).thenAnswer(invocation -> new CourseAnswer());
        java.util.concurrent.atomic.AtomicInteger ids = new java.util.concurrent.atomic.AtomicInteger();
        when(answerRepository.save(any(CourseAnswer.class))).thenAnswer(invocation -> {
            CourseAnswer saved = invocation.getArgument(0);
            saved.setId("a-" + ids.incrementAndGet());
            return saved;
        });
        when(mapper.toDto(any(CourseAnswer.class))).thenAnswer(invocation -> {
            AnswerView view = new AnswerView();
            view.setId(((CourseAnswer) invocation.getArgument(0)).getId());
            view.setUserId("instructor-1");
            return view;
        });
        when(answerRepository.countByParentAnswerIdIn(any())).thenReturn(java.util.Map.of());

        List<AnswerView> created = answers.createAnswers("instructor-1", List.of(first, second), "Use a cache.", true);

        assertThat(created).extracting(AnswerView::getId).containsExactly("a-1", "a-2");
        verify(authorizationService, times(1)).canParticipateInCourse("instructor-1", "course-1");
        verify(authorizationService, times(1)).isCourseInstructor("course-1", "instructor-1");
        verify(userClient, times(1)).getUsersByIds(any());
        verify(eventPublisher, times(2)).publishAnswerCreatedEvent(any());
        ArgumentCaptor<CourseAnswer> saved = ArgumentCaptor.forClass(CourseAnswer.class);
        verify(answerRepository, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(CourseAnswer::getAiAssisted).containsExactly(true, true);
        assertThat(saved.getAllValues()).extracting(CourseAnswer::getIsInstructorAnswer).containsExactly(true, true);
    }

    @Test
    void outsiderCannotReadTheCourseQnA() {
        stubQuestionAndAnswer();

        assertNotEnrolled(() -> questions.getQuestionsByCourse("course-1", null, "outsider", 1, 10, null, null, false));
        assertNotEnrolled(() -> questions.findSimilarQuestions("course-1", null, "range(5) thiếu số 5", "outsider"));
        assertNotEnrolled(() -> questions.getQuestionById("question-1", "outsider"));
        assertNotEnrolled(() -> answers.getAnswersForQuestion("question-1", "outsider", 1, 10, null));
        assertNotEnrolled(() -> answers.getReplies("answer-1", "outsider", 1, 10, null));

        verify(questionRepository, never()).search(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any());
        verify(questionRepository, never()).findSimilar(any(), any(), any(), org.mockito.ArgumentMatchers.anyDouble(),
                org.mockito.ArgumentMatchers.anyInt());
        verifyNoInteractions(mapper);
    }

    @Test
    void outsiderCannotWriteToTheCourseQnA() {
        stubQuestionAndAnswer();
        CreateQuestionCommand question = new CreateQuestionCommand();
        question.setCourseId("course-1");
        CreateAnswerCommand answer = new CreateAnswerCommand();
        answer.setContent("Me too.");
        CreateQnAReportCommand report = new CreateQnAReportCommand();
        report.setReason("spam");

        assertNotEnrolled(() -> questions.createQuestion("outsider", question));
        assertNotEnrolled(() -> answers.createAnswer("outsider", "question-1", answer));
        assertNotEnrolled(() -> questions.upvoteQuestion("outsider", "question-1"));
        assertNotEnrolled(() -> answers.upvoteAnswer("outsider", "answer-1"));
        assertNotEnrolled(() -> questions.reportQuestion("outsider", "question-1", report));
        assertNotEnrolled(() -> answers.reportAnswer("outsider", "answer-1", report));
        assertNotEnrolled(() -> answers.markAnswerHelpful("outsider", "answer-1"));
        assertNotEnrolled(() -> answers.unmarkAnswerHelpful("outsider", "answer-1"));

        verify(questionRepository, never()).save(any());
        verify(answerRepository, never()).save(any());
        verifyNoInteractions(questionUpvoteRepository, answerUpvoteRepository, answerHelpfulMarkRepository, reportRepository,
                eventPublisher);
    }

    @Test
    void teamMemberBelowManagerAnswersWithoutTheInstructorBadge() {
        participates("editor-1");
        when(mapper.toModel(any(CreateAnswerCommand.class))).thenAnswer(invocation -> new CourseAnswer());
        when(answerRepository.save(any(CourseAnswer.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(mapper.toDto(any(CourseAnswer.class))).thenAnswer(invocation -> new AnswerView());
        CreateAnswerCommand command = new CreateAnswerCommand();
        command.setContent("Look at 01:20.");

        answers.createAnswer("editor-1", "question-1", command);

        ArgumentCaptor<CourseAnswer> saved = ArgumentCaptor.forClass(CourseAnswer.class);
        verify(answerRepository).save(saved.capture());
        assertThat(saved.getValue().getIsInstructorAnswer()).isFalse();
    }

    private void stubQuestionAndAnswer() {
        CourseQuestion question = new CourseQuestion();
        question.setId("question-1");
        question.setCourseId("course-1");
        when(questionRepository.findById("question-1")).thenReturn(Optional.of(question));
        when(answerRepository.findById("answer-1")).thenReturn(Optional.of(answer("answer-1", null)));
    }

    private void assertNotEnrolled(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(ForbiddenException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NOT_ENROLLED_IN_COURSE);
    }

    /** The user may take part in course-1, the course of question-1. */
    private void participates(String userId) {
        CourseQuestion question = new CourseQuestion();
        question.setId("question-1");
        question.setCourseId("course-1");
        when(questionRepository.findById("question-1")).thenReturn(Optional.of(question));
        when(authorizationService.canParticipateInCourse(userId, "course-1")).thenReturn(true);
    }

    private CourseAnswer answer(String id, String parentAnswerId) {
        CourseAnswer answer = new CourseAnswer();
        answer.setId(id);
        answer.setQuestionId("question-1");
        answer.setParentAnswerId(parentAnswerId);
        answer.setUserId("author-1");
        answer.setContent("answer");
        return answer;
    }
}
