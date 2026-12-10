package com.cinx.learning.lab.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Port for learners' saved lab code. */
public interface LabWorkspaceRepository {
    Optional<LabWorkspace> find(String userId, String lessonId, String runtimeId);

    List<LabWorkspace> findByUserIdAndLessonId(String userId, String lessonId);

    LabWorkspace save(LabWorkspace workspace);

    void deleteByLessonIds(Collection<String> lessonIds);
}
