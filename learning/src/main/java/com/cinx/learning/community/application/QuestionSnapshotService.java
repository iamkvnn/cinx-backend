package com.cinx.learning.community.application;

import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.community.application.query.QuestionSnapshot;
import com.cinx.learning.community.domain.CourseAnswer;
import com.cinx.learning.community.domain.CourseAnswerRepository;
import com.cinx.learning.community.domain.CourseQuestion;
import com.cinx.learning.community.domain.CourseQuestionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** The question a background Q&A draft is written for, read with the assistant's service identity. */
@Service
@RequiredArgsConstructor
public class QuestionSnapshotService implements IQuestionSnapshotService {
    private final CourseQuestionRepository questionRepository;
    private final CourseAnswerRepository answerRepository;
    private final CatalogLookup catalogLookup;

    @Override
    @Transactional(readOnly = true)
    public QuestionSnapshot snapshot(String questionId) {
        CourseQuestion question = questionRepository.findById(questionId)
                .orElseThrow(() -> new NotFoundException("Question not found"));
        List<CourseAnswer> answers = answerRepository.findByQuestionId(questionId);
        String ownerId = catalogLookup.course(question.getCourseId()).map(CourseInfo::getInstructorId).orElse(null);
        return new QuestionSnapshot(question.getId(), question.getCourseId(), question.getLessonId(), question.getTitle(),
                question.getContent(), answers.size(),
                answers.stream().anyMatch(answer -> Boolean.TRUE.equals(answer.getIsInstructorAnswer())), ownerId);
    }
}
