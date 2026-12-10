package com.cinx.learning.community.application;

import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.community.application.command.CreateAnswerCommand;
import com.cinx.learning.community.application.command.CreateQnAReportCommand;
import com.cinx.learning.community.application.command.UpdateAnswerCommand;
import com.cinx.learning.community.application.event.CourseAnswerCreatedEvent;
import com.cinx.learning.community.application.mapper.CourseQnAMapper;
import com.cinx.learning.community.application.query.AnswerView;
import com.cinx.learning.community.domain.AnswerHelpfulMark;
import com.cinx.learning.community.domain.AnswerHelpfulMarkRepository;
import com.cinx.learning.community.domain.AnswerUpvote;
import com.cinx.learning.community.domain.AnswerUpvoteRepository;
import com.cinx.learning.community.domain.CourseAnswer;
import com.cinx.learning.community.domain.CourseAnswerRepository;
import com.cinx.learning.community.domain.CourseQuestion;
import com.cinx.learning.community.domain.CourseQuestionRepository;
import com.cinx.learning.community.domain.Report;
import com.cinx.learning.community.domain.ReportRepository;
import com.cinx.learning.community.domain.ReportType;
import com.cinx.learning.shared.application.LearningAuthorizationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CourseAnswerService implements ICourseAnswerService {
    private final CourseQuestionRepository questionRepository;
    private final CourseAnswerRepository answerRepository;
    private final AnswerUpvoteRepository answerUpvoteRepository;
    private final AnswerHelpfulMarkRepository answerHelpfulMarkRepository;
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

    private CourseAnswer findAnswer(String answerId) {
        return answerRepository.findById(answerId).orElseThrow(() -> new NotFoundException("Answer not found"));
    }

    private CourseAnswer findOwnAnswer(String userId, String answerId) {
        CourseAnswer answer = findAnswer(answerId);
        if (!answer.getUserId().equals(userId)) {
            throw new ForbiddenException(ErrorCode.NOT_RESOURCE_OWNER, "Not the owner");
        }
        return answer;
    }

    /** The answer, after checking that the user may take part in the course of its question. */
    private CourseAnswer requireParticipantOfAnswer(String userId, String answerId) {
        CourseAnswer answer = findAnswer(answerId);
        CourseQuestion question = questionRepository.findById(answer.getQuestionId())
                .orElseThrow(() -> new NotFoundException("Question not found"));
        requireParticipant(userId, question.getCourseId());
        return answer;
    }

    @Override
    @Transactional
    public AnswerView createAnswer(String userId, String questionId, CreateAnswerCommand request) {
        CourseQuestion question = questionRepository.findById(questionId)
                .orElseThrow(() -> new NotFoundException("Question not found"));

        requireParticipant(userId, question.getCourseId());
        // every team member may answer; the instructor badge stays with owners and managers
        boolean instructorAnswer = authorizationService.isCourseInstructor(question.getCourseId(), userId);

        return views.answerView(saveAnswer(userId, question, request, instructorAnswer), userId);
    }

    @Override
    @Transactional
    public List<AnswerView> createAnswers(String userId, List<CourseQuestion> questions, String content, Boolean aiAssisted) {
        Map<String, Boolean> instructorByCourse = new HashMap<>();
        for (CourseQuestion question : questions) {
            instructorByCourse.computeIfAbsent(question.getCourseId(), courseId -> {
                requireParticipant(userId, courseId);
                return authorizationService.isCourseInstructor(courseId, userId);
            });
        }
        List<CourseAnswer> saved = new ArrayList<>();
        for (CourseQuestion question : questions) {
            CreateAnswerCommand command = new CreateAnswerCommand();
            command.setQuestionId(question.getId());
            command.setContent(content);
            command.setAiAssisted(aiAssisted);
            saved.add(saveAnswer(userId, question, command, instructorByCourse.get(question.getCourseId())));
        }
        Map<String, AnswerView> byId = views.answerViews(saved, userId);
        List<AnswerView> created = saved.stream().map(a -> byId.get(a.getId())).toList();
        views.attachAnswerAuthors(created);
        return created;
    }

    private CourseAnswer saveAnswer(String userId, CourseQuestion question, CreateAnswerCommand request, boolean instructorAnswer) {
        CourseAnswer answer = mapper.toModel(request);
        answer.setUserId(userId);
        answer.setQuestionId(question.getId());
        answer.setUpvoteCount(defaultCount(answer.getUpvoteCount()));
        answer.setIsInstructorAnswer(instructorAnswer);
        answer.setAiAssisted(Boolean.TRUE.equals(request.getAiAssisted()));

        String parentAuthorId = null;
        if (request.getParentAnswerId() != null) {
            CourseAnswer parent = answerRepository.findById(request.getParentAnswerId())
                    .orElseThrow(() -> new NotFoundException("Parent answer not found"));
            answer.setDepth(defaultCount(parent.getDepth()) + 1);
            parentAuthorId = parent.getUserId();
        } else {
            answer.setDepth(0);
        }

        answer = answerRepository.save(answer);

        CourseAnswerCreatedEvent event = CourseAnswerCreatedEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .answerId(answer.getId())
                .questionId(question.getId())
                .courseId(question.getCourseId())
                .questionAuthorId(question.getUserId())
                .parentAnswerAuthorId(parentAuthorId)
                .answeredByUserId(userId)
                .occurredAt(Instant.now())
                .build();
        eventPublisher.publishAnswerCreatedEvent(event);
        return answer;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<AnswerView> getAnswersForQuestion(String questionId, String currentUserId, int page, int size, String sort) {
        CourseQuestion question = questionRepository.findById(questionId)
                .orElseThrow(() -> new NotFoundException("Question not found"));
        requireParticipant(currentUserId, question.getCourseId());
        PageResult<CourseAnswer> answers = answerRepository.findByQuestionIdAndParentAnswerIdIsNullOrderByCreatedAtAsc(questionId, new PageQuery(page, size, sort));
        return withAuthors(answers, currentUserId);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<AnswerView> getReplies(String parentAnswerId, String currentUserId, int page, int size, String sort) {
        requireParticipantOfAnswer(currentUserId, parentAnswerId);
        PageResult<CourseAnswer> replies = answerRepository.findByParentAnswerIdOrderByCreatedAtAsc(parentAnswerId, new PageQuery(page, size, sort));
        return withAuthors(replies, currentUserId);
    }

    private PageResult<AnswerView> withAuthors(PageResult<CourseAnswer> answers, String currentUserId) {
        Map<String, AnswerView> byId = views.answerViews(answers.content(), currentUserId);
        PageResult<AnswerView> dtos = answers.map(a -> byId.get(a.getId()));
        views.attachAnswerAuthors(dtos.content());
        return dtos;
    }

    @Override
    @Transactional
    public AnswerView updateAnswer(String userId, String answerId, UpdateAnswerCommand request) {
        CourseAnswer answer = findOwnAnswer(userId, answerId);
        mapper.partialUpdate(answer, request);
        answer = answerRepository.save(answer);
        return views.answerView(answer, userId);
    }

    @Override
    @Transactional
    public void deleteAnswer(String userId, String answerId) {
        answerRemoval.deleteTree(findOwnAnswer(userId, answerId));
    }

    @Override
    @Transactional
    public void deleteAnswerByAdmin(String answerId) {
        answerRemoval.deleteTree(findAnswer(answerId));
    }

    @Override
    @Transactional
    public void upvoteAnswer(String userId, String answerId) {
        CourseAnswer answer = requireParticipantOfAnswer(userId, answerId);

        AnswerUpvote existingUpvote = answerUpvoteRepository.findByAnswerIdAndUserId(answerId, userId)
                .orElse(null);
        if (existingUpvote != null) {
            answerUpvoteRepository.delete(existingUpvote);
            answer.setUpvoteCount(Math.max(0, defaultCount(answer.getUpvoteCount()) - 1));
            answerRepository.save(answer);
            return;
        }

        AnswerUpvote upvote = AnswerUpvote.builder()
                .answerId(answerId)
                .userId(userId)
                .build();
        answerUpvoteRepository.save(upvote);

        answer.setUpvoteCount(defaultCount(answer.getUpvoteCount()) + 1);
        answerRepository.save(answer);
    }

    @Override
    @Transactional
    public void markAnswerHelpful(String userId, String answerId) {
        requireParticipantOfAnswer(userId, answerId);

        if (answerHelpfulMarkRepository.existsByAnswerIdAndUserId(answerId, userId)) {
            return;
        }

        answerHelpfulMarkRepository.save(AnswerHelpfulMark.builder()
                .answerId(answerId)
                .userId(userId)
                .build());
    }

    @Override
    @Transactional
    public void unmarkAnswerHelpful(String userId, String answerId) {
        requireParticipantOfAnswer(userId, answerId);
        answerHelpfulMarkRepository.deleteByAnswerIdAndUserId(answerId, userId);
    }

    @Override
    @Transactional
    public void reportAnswer(String userId, String answerId, CreateQnAReportCommand request) {
        requireParticipantOfAnswer(userId, answerId);
        Report report = Report.builder()
                .refId(answerId)
                .type(ReportType.ANSWER)
                .reporterId(userId)
                .reason(request.getReason())
                .build();
        reportRepository.save(report);
    }

    private int defaultCount(Integer value) {
        return value == null ? 0 : value;
    }
}
