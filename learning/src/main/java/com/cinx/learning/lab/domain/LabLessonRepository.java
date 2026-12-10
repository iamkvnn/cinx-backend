package com.cinx.learning.lab.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Port for the stored lab drafts with their languages, test cases and hints. */
public interface LabLessonRepository {
    Optional<LabLesson> findById(String lessonId);

    /** The labs of these lessons; a lesson without a lab is left out */
    List<LabLesson> findAllByIds(Collection<String> lessonIds);

    LabLesson save(LabLesson lab);

    void deleteByLessonIds(Collection<String> lessonIds);
}
