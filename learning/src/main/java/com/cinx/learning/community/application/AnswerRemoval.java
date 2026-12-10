package com.cinx.learning.community.application;

import com.cinx.learning.community.domain.AnswerHelpfulMarkRepository;
import com.cinx.learning.community.domain.AnswerUpvoteRepository;
import com.cinx.learning.community.domain.CourseAnswer;
import com.cinx.learning.community.domain.CourseAnswerRepository;
import com.cinx.learning.community.domain.ReportRepository;
import com.cinx.learning.community.domain.ReportType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

/** Deletes answers together with the upvotes, helpful marks and reports that hang off them. Callers hold the transaction. */
@Component
@RequiredArgsConstructor
class AnswerRemoval {
    private final CourseAnswerRepository answerRepository;
    private final AnswerUpvoteRepository answerUpvoteRepository;
    private final AnswerHelpfulMarkRepository answerHelpfulMarkRepository;
    private final ReportRepository reportRepository;

    /** The answer and every reply below it. */
    void deleteTree(CourseAnswer answer) {
        LinkedHashSet<String> answerIds = new LinkedHashSet<>();
        answerIds.add(answer.getId());
        // one query per level of the reply tree, not one per answer
        List<String> level = List.of(answer.getId());
        while (!level.isEmpty()) {
            level = answerRepository.findByParentAnswerIdIn(level).stream()
                    .map(CourseAnswer::getId)
                    .filter(answerIds::add)
                    .toList();
        }
        deleteAll(answerIds);
    }

    /** Every answer of a question, replies included (they carry the same question id). */
    void deleteOfQuestion(String questionId) {
        deleteAll(answerRepository.findByQuestionId(questionId).stream().map(CourseAnswer::getId).toList());
    }

    private void deleteAll(Collection<String> ids) {
        if (ids.isEmpty()) {
            return;
        }
        List<String> idList = List.copyOf(ids);
        answerUpvoteRepository.deleteByAnswerIdIn(idList);
        answerHelpfulMarkRepository.deleteByAnswerIdIn(idList);
        reportRepository.deleteByRefIdInAndType(idList, ReportType.ANSWER);
        answerRepository.deleteByIdIn(idList);
    }
}
