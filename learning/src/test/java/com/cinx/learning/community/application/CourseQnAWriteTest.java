package com.cinx.learning.community.application;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.community.application.command.CreateAnswerCommand;
import com.cinx.learning.community.application.command.CreateQnAReportCommand;
import com.cinx.learning.community.application.command.CreateQuestionCommand;
import com.cinx.learning.community.application.command.UpdateAnswerCommand;
import com.cinx.learning.community.application.command.UpdateQuestionCommand;
import com.cinx.learning.community.application.event.CourseAnswerCreatedEvent;
import com.cinx.learning.community.application.event.CourseQuestionCreatedEvent;
import com.cinx.learning.community.application.mapper.CourseQnAMapper;
import com.cinx.learning.community.application.query.AnswerView;
import com.cinx.learning.community.application.query.QuestionView;
import com.cinx.learning.community.application.query.UserSummaryView;
import com.cinx.learning.community.domain.AnswerHelpfulMarkRepository;
import com.cinx.learning.community.domain.AnswerUpvote;
import com.cinx.learning.community.domain.AnswerUpvoteRepository;
import com.cinx.learning.community.domain.CourseAnswer;
import com.cinx.learning.community.domain.CourseAnswerRepository;
import com.cinx.learning.community.domain.CourseQuestion;
import com.cinx.learning.community.domain.CourseQuestionRepository;
import com.cinx.learning.community.domain.QuestionUpvote;
import com.cinx.learning.community.domain.QuestionUpvoteRepository;
import com.cinx.learning.community.domain.Report;
import com.cinx.learning.community.domain.ReportRepository;
import com.cinx.learning.community.domain.ReportType;
import com.cinx.learning.shared.application.LearningAuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CourseQnAWriteTest {
    @Mock
    private CourseQuestionRepository questionRepository;
    @Mock
    private CourseAnswerRepository answerRepository;
    @Mock
    private QuestionUpvoteRepository questionUpvotes;
    @Mock
    private AnswerUpvoteRepository answerUpvotes;
    @Mock
    private AnswerHelpfulMarkRepository helpfulMarks;
    @Mock
    private ReportRepository reports;
    @Mock
    private CourseQnAMapper mapper;
    @Mock
    private UserSummaryDirectory users;
    @Mock
    private LearningAuthorizationService authorization;
    @Mock
    private CourseQnAEvents events;

    private CourseQuestionService questions;
    private CourseAnswerService answers;
    private CourseQuestion question;
    private CourseAnswer answer;

    @BeforeEach
    void setUp() {
        QnAViews views = new QnAViews(questionUpvotes, answerUpvotes, answerRepository, helpfulMarks, mapper, users);
        AnswerRemoval removal = new AnswerRemoval(answerRepository, answerUpvotes, helpfulMarks, reports);
        questions = new CourseQuestionService(questionRepository, questionUpvotes, reports, mapper, authorization, events, views, removal);
        answers = new CourseAnswerService(questionRepository, answerRepository, answerUpvotes, helpfulMarks, reports, mapper,
                authorization, events, views, removal);

        question = new CourseQuestion();
        question.setId("q1");
        question.setCourseId("c1");
        question.setUserId("asker");
        question.setTitle("Why?");
        answer = new CourseAnswer();
        answer.setId("a1");
        answer.setQuestionId("q1");
        answer.setUserId("asker");
        when(questionRepository.findById("q1")).thenReturn(Optional.of(question));
        when(answerRepository.findById("a1")).thenReturn(Optional.of(answer));
        when(authorization.canParticipateInCourse("asker", "c1")).thenReturn(true);
        when(questionRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(answerRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(mapper.toDto(any(CourseQuestion.class))).thenAnswer(call -> {
            CourseQuestion source = call.getArgument(0);
            QuestionView view = new QuestionView();
            view.setId(source.getId());
            view.setUserId(source.getUserId());
            return view;
        });
        when(mapper.toDto(any(CourseAnswer.class))).thenAnswer(call -> {
            CourseAnswer source = call.getArgument(0);
            AnswerView view = new AnswerView();
            view.setId(source.getId());
            view.setUserId(source.getUserId());
            return view;
        });
    }

    @Test
    void creatingAQuestionSavesItPublishesTheEventAndAttachesTheAuthor() {
        when(mapper.toModel(any(CreateQuestionCommand.class))).thenReturn(question);
        question.setUpvoteCount(null);
        UserSummaryView author = new UserSummaryView("asker", "Ann", null, null, null);
        when(users.getUsersByIds(List.of("asker"))).thenReturn(new ApiResponse<>(true, "ok", List.of(author)));
        when(questionUpvotes.findQuestionIdsByUserIdAndQuestionIdIn("asker", List.of("q1"))).thenReturn(List.of("q1"));
        when(answerRepository.countByQuestionIdIn(List.of("q1"))).thenReturn(Map.of("q1", 3));
        CreateQuestionCommand command = new CreateQuestionCommand();
        command.setCourseId("c1");

        QuestionView view = questions.createQuestion("asker", command);

        assertThat(question.getUpvoteCount()).isZero();
        assertThat(view.getUser()).isSameAs(author);
        assertThat(view.getHasUpvoted()).isTrue();
        assertThat(view.getAnswersCount()).isEqualTo(3);
        ArgumentCaptor<CourseQuestionCreatedEvent> event = ArgumentCaptor.forClass(CourseQuestionCreatedEvent.class);
        verify(events).publishQuestionCreatedEvent(event.capture());
        assertThat(event.getValue().getQuestionTitle()).isEqualTo("Why?");
        assertThat(event.getValue().getAskedByUserId()).isEqualTo("asker");
    }

    @Test
    void aFailingUserServiceHidesNamesWithoutFailingTheRead() {
        when(users.getUsersByIds(any())).thenThrow(new IllegalStateException("down"));
        assertThat(questions.getQuestionById("q1", "asker").getUser()).isNull();

        org.mockito.Mockito.reset(users);
        assertThat(questions.getQuestionById("q1", "asker").getUser()).isNull();
    }

    @Test
    void listAndSimilarSearchReturnViewsInRepositoryOrder() {
        when(questionRepository.search(any(), any(), any(), anyBoolean(), any()))
                .thenReturn(new PageResult<>(List.of(question), 1, 10, 1));
        when(questionRepository.findSimilar(any(), any(), any(), anyDouble(), anyInt())).thenReturn(List.of(question));

        assertThat(questions.getQuestionsByCourse("c1", " ", "asker", 1, 10, " why ", null, true).content())
                .extracting(QuestionView::getId).containsExactly("q1");
        assertThat(questions.findSimilarQuestions("c1", null, "vòng lặp range thiếu số năm", "asker"))
                .extracting(QuestionView::getId).containsExactly("q1");
    }

    @Test
    void similarSearchIgnoresShortOrEmptyText() {
        assertThat(questions.findSimilarQuestions("c1", null, null, "asker")).isEmpty();
        assertThat(questions.findSimilarQuestions("c1", null, "  hi  ", "asker")).isEmpty();
        assertThat(questions.findSimilarQuestions("c1", null, "?!?!?!?!?!?!", "asker")).isEmpty();
        verify(questionRepository, never()).findSimilar(any(), any(), any(), anyDouble(), anyInt());
    }

    @Test
    void onlyTheOwnerEditsOrDeletesAQuestion() {
        assertThatThrownBy(() -> questions.updateQuestion("other", "q1", new UpdateQuestionCommand()))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> questions.deleteQuestion("other", "q1")).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> questions.deleteQuestion("asker", "nope")).isInstanceOf(NotFoundException.class);

        assertThat(questions.updateQuestion("asker", "q1", new UpdateQuestionCommand()).getId()).isEqualTo("q1");
        questions.deleteQuestion("asker", "q1");

        verify(questionRepository).delete(question);
        verify(questionUpvotes).deleteByQuestionId("q1");
        verify(reports).deleteByRefIdAndType("q1", ReportType.QUESTION);
    }

    @Test
    void upvotingTogglesTheQuestionCountAndNeverGoesNegative() {
        question.setUpvoteCount(null);
        when(questionUpvotes.findByQuestionIdAndUserId("q1", "asker")).thenReturn(Optional.empty());
        questions.upvoteQuestion("asker", "q1");
        assertThat(question.getUpvoteCount()).isEqualTo(1);
        verify(questionUpvotes).save(any(QuestionUpvote.class));

        QuestionUpvote existing = new QuestionUpvote();
        when(questionUpvotes.findByQuestionIdAndUserId("q1", "asker")).thenReturn(Optional.of(existing));
        question.setUpvoteCount(0);
        questions.upvoteQuestion("asker", "q1");
        assertThat(question.getUpvoteCount()).isZero();
        verify(questionUpvotes).delete(existing);
    }

    @Test
    void upvotingTogglesTheAnswerCount() {
        answer.setUpvoteCount(null);
        when(answerUpvotes.findByAnswerIdAndUserId("a1", "asker")).thenReturn(Optional.empty());
        answers.upvoteAnswer("asker", "a1");
        assertThat(answer.getUpvoteCount()).isEqualTo(1);
        verify(answerUpvotes).save(any(AnswerUpvote.class));

        AnswerUpvote existing = new AnswerUpvote();
        when(answerUpvotes.findByAnswerIdAndUserId("a1", "asker")).thenReturn(Optional.of(existing));
        answers.upvoteAnswer("asker", "a1");
        assertThat(answer.getUpvoteCount()).isZero();
        verify(answerUpvotes).delete(existing);
    }

    @Test
    void reportsRecordWhatWasReportedAndWhy() {
        CreateQnAReportCommand command = new CreateQnAReportCommand();
        command.setReason("spam");

        questions.reportQuestion("asker", "q1", command);
        answers.reportAnswer("asker", "a1", command);

        ArgumentCaptor<Report> report = ArgumentCaptor.forClass(Report.class);
        verify(reports, times(2)).save(report.capture());
        assertThat(report.getAllValues()).extracting(Report::getRefId).containsExactly("q1", "a1");
        assertThat(report.getAllValues()).extracting(Report::getType).containsExactly(ReportType.QUESTION, ReportType.ANSWER);
        assertThat(report.getAllValues()).extracting(Report::getReason).containsOnly("spam");
    }

    @Test
    void aReplySitsOneLevelBelowItsParentAndNotifiesItsAuthor() {
        CourseAnswer parent = new CourseAnswer();
        parent.setUserId("parent-author");
        parent.setDepth(1);
        when(answerRepository.findById("p1")).thenReturn(Optional.of(parent));
        when(mapper.toModel(any(CreateAnswerCommand.class))).thenReturn(answer);
        CreateAnswerCommand command = new CreateAnswerCommand();
        command.setParentAnswerId("p1");

        answers.createAnswer("asker", "q1", command);

        assertThat(answer.getDepth()).isEqualTo(2);
        ArgumentCaptor<CourseAnswerCreatedEvent> event = ArgumentCaptor.forClass(CourseAnswerCreatedEvent.class);
        verify(events).publishAnswerCreatedEvent(event.capture());
        assertThat(event.getValue().getParentAnswerAuthorId()).isEqualTo("parent-author");
        assertThat(event.getValue().getQuestionAuthorId()).isEqualTo("asker");

        command.setParentAnswerId("gone");
        assertThatThrownBy(() -> answers.createAnswer("asker", "q1", command))
                .isInstanceOf(NotFoundException.class).hasMessage("Parent answer not found");
        assertThatThrownBy(() -> answers.createAnswer("asker", "nope", command)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void onlyTheOwnerEditsOrDeletesAnAnswer() {
        assertThatThrownBy(() -> answers.updateAnswer("other", "a1", new UpdateAnswerCommand()))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> answers.deleteAnswer("other", "a1")).isInstanceOf(ForbiddenException.class);

        assertThat(answers.updateAnswer("asker", "a1", new UpdateAnswerCommand()).getId()).isEqualTo("a1");
        answers.deleteAnswer("asker", "a1");

        verify(answerRepository).deleteByIdIn(List.of("a1"));
    }
}
