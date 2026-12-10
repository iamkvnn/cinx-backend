package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabAttemptRepository;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabReleaseRepository;
import com.cinx.learning.lab.domain.LabWorkspaceRepository;
import com.cinx.learning.shared.application.CourseDeletionHook;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;

/** A deleted draft course takes its labs along: drafts, releases, attempts and learners' saved code. */
@Component
@RequiredArgsConstructor
class LabCourseDeletion implements CourseDeletionHook {
    private final LabLessonRepository labs;
    private final LabReleaseRepository releases;
    private final LabAttemptRepository attempts;
    private final LabWorkspaceRepository workspaces;

    @Override
    public void onCourseDeleted(String courseId, Collection<String> lessonStableIds) {
        if (lessonStableIds.isEmpty()) {
            return;
        }
        attempts.deleteByLessonIds(lessonStableIds);
        workspaces.deleteByLessonIds(lessonStableIds);
        releases.deleteByLessonIds(lessonStableIds);
        labs.deleteByLessonIds(lessonStableIds);
    }
}
