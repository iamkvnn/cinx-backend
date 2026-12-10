package com.cinx.learning.community.application;

import com.cinx.learning.community.application.query.QuestionSnapshot;

public interface IQuestionSnapshotService {
    QuestionSnapshot snapshot(String questionId);
}
