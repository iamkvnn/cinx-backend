package com.cinx.learning.community.application;

import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.community.application.command.CreateQnAReportCommand;
import com.cinx.learning.community.application.command.CreateQuestionCommand;
import com.cinx.learning.community.application.command.UpdateQuestionCommand;
import com.cinx.learning.community.application.event.CourseQuestionCreatedEvent;
import com.cinx.learning.community.application.mapper.CourseQnAMapper;
import com.cinx.learning.community.application.query.QuestionView;
import com.cinx.learning.community.domain.CourseQuestion;
import com.cinx.learning.community.domain.CourseQuestionRepository;
import com.cinx.learning.community.domain.QuestionUpvote;
import com.cinx.learning.community.domain.QuestionUpvoteRepository;
import com.cinx.learning.community.domain.Report;
import com.cinx.learning.community.domain.ReportRepository;
import com.cinx.learning.community.domain.ReportType;
import com.cinx.learning.shared.application.LearningAuthorizationService;
import com.cinx.learning.shared.application.Text;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CourseQuestionService implements ICourseQuestionService {
    private static final int SIMILAR_MIN_CHARS = 8;
    private static final int SIMILAR_MAX_CHARS = 300;
    private static final int SIMILAR_LIMIT = 5;
    // InnoDB relevance, 2026-10-13 probe of 12 questions: real matches 0.6-5.5, a lone common word such as "lỗi" <= 0.29
    private static final double SIMILAR_MIN_SCORE = 0.5;

    private final CourseQuestionRepository questionRepository;
    private final QuestionUpvoteRepository questionUpvoteRepository;
    private final ReportRepository reportRepository;
    private final CourseQnAMapper mapper;
    private final LearningAuthorizationService authorizationService;
    private final CourseQnAEvents eventPublisher;
    private final QnAViews views;
    private final AnswerRemoval answerRemoval;

    private void requireParticipant(String userId, String courseId) {
        if (!authorizationService.canParticipateInCourse(userId, courseId)) {
            throw new ForbiddenException(ErrorCode.NOT_ENROLLED_IN_COURSE, "Not enrolled in this course");
        }
    }

    private CourseQuestion findQuestion(String questionId) {
        return questionRepository.findById(questionId).orElseThrow(() -> new NotFoundException("Question not found"));
    }

    private CourseQuestion findOwnQuestion(String userId, String questionId) {
        CourseQuestion question = findQuestion(questionId);
        if (!question.getUserId().equals(userId)) {
            throw new ForbiddenException(ErrorCode.NOT_RESOURCE_OWNER, "Not the owner");
        }
        return question;
    }

    @Override
    @Transactional
    public QuestionView createQuestion(String userId, CreateQuestionCommand request) {
        requireParticipant(userId, request.getCourseId());

        CourseQuestion question = mapper.toModel(request);
        question.setUserId(userId);
        question.setUpvoteCount(defaultCount(question.getUpvoteCount()));
        question = questionRepository.save(question);

        CourseQuestionCreatedEvent event = CourseQuestionCreatedEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .questionId(question.getId())
                .courseId(question.getCourseId())
                .lessonId(question.getLessonId())
                .askedByUserId(userId)
                .questionTitle(question.getTitle())
                .occurredAt(Instant.now())
                .build();
        eventPublisher.publishQuestionCreatedEvent(event);

        return views.questionView(question, userId);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<QuestionView> getQuestionsByCourse(String courseId, String lessonId, String currentUserId, int page, int size, String query, String sort, boolean unanswered) {
        requireParticipant(currentUserId, courseId);
        PageQuery pageable = new PageQuery(page, size, sort);
        PageResult<CourseQuestion> courseQuestionPage = questionRepository.search(courseId, Text.trimToNull(lessonId), Text.trimToNull(query), unanswered, pageable);
        Map<String, QuestionView> byId = views.questionViews(courseQuestionPage.content(), currentUserId);
        PageResult<QuestionView> questions = courseQuestionPage.map(q -> byId.get(q.getId()));
        views.attachQuestionAuthors(questions.content());
        return questions;
    }

    @Override
    @Transactional(readOnly = true)
    public QuestionView getQuestionById(String questionId, String currentUserId) {
        CourseQuestion question = findQuestion(questionId);
        requireParticipant(currentUserId, question.getCourseId());
        return views.questionView(question, currentUserId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<QuestionView> findSimilarQuestions(String courseId, String lessonId, String text, String currentUserId) {
        requireParticipant(currentUserId, courseId);
        String trimmed = text == null ? "" : text.strip();
        if (trimmed.length() < SIMILAR_MIN_CHARS) {
            return List.of();
        }
        String terms = QuestionSearchTerms.of(trimmed.substring(0, Math.min(trimmed.length(), SIMILAR_MAX_CHARS)));
        if (terms.isEmpty()) {
            return List.of();
        }
        List<CourseQuestion> similar = questionRepository.findSimilar(courseId, Text.trimToNull(lessonId), terms, SIMILAR_MIN_SCORE, SIMILAR_LIMIT);
        Map<String, QuestionView> byId = views.questionViews(similar, currentUserId);
        List<QuestionView> questions = similar.stream().map(q -> byId.get(q.getId())).toList();
        views.attachQuestionAuthors(questions);
        return questions;
    }

    @Override
    @Transactional
    public QuestionView updateQuestion(String userId, String questionId, UpdateQuestionCommand request) {
        CourseQuestion question = findOwnQuestion(userId, questionId);
        mapper.partialUpdate(question, request);
        question = questionRepository.save(question);
        return views.questionView(question, userId);
    }

    @Override
    @Transactional
    public void deleteQuestion(String userId, String questionId) {
        deleteQuestionContent(findOwnQuestion(userId, questionId));
    }

    @Override
    @Transactional
    public void deleteQuestionByAdmin(String questionId) {
        deleteQuestionContent(findQuestion(questionId));
    }

    private void deleteQuestionContent(CourseQuestion question) {
        answerRemoval.deleteOfQuestion(question.getId());
        questionUpvoteRepository.deleteByQuestionId(question.getId());
        reportRepository.deleteByRefIdAndType(question.getId(), ReportType.QUESTION);
        questionRepository.delete(question);
    }

    @Override
    @Transactional
    public void upvoteQuestion(String userId, String questionId) {
        CourseQuestion question = findQuestion(questionId);

        requireParticipant(userId, question.getCourseId());

        QuestionUpvote existingUpvote = questionUpvoteRepository.findByQuestionIdAndUserId(questionId, userId)
                .orElse(null);
        if (existingUpvote != null) {
            questionUpvoteRepository.delete(existingUpvote);
            question.setUpvoteCount(Math.max(0, defaultCount(question.getUpvoteCount()) - 1));
            questionRepository.save(question);
            return;
        }

        QuestionUpvote upvote = QuestionUpvote.builder()
                .questionId(questionId)
                .userId(userId)
                .build();
        questionUpvoteRepository.save(upvote);

        question.setUpvoteCount(defaultCount(question.getUpvoteCount()) + 1);
        questionRepository.save(question);
    }

    @Override
    @Transactional
    public void reportQuestion(String userId, String questionId, CreateQnAReportCommand request) {
        CourseQuestion question = findQuestion(questionId);
        requireParticipant(userId, question.getCourseId());
        Report report = Report.builder()
                .refId(questionId)
                .type(ReportType.QUESTION)
                .reporterId(userId)
                .reason(request.getReason())
                .build();
        reportRepository.save(report);
    }

    private int defaultCount(Integer value) {
        return value == null ? 0 : value;
    }
}
