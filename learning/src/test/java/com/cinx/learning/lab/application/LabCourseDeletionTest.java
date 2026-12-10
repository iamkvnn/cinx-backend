package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabAttemptRepository;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabReleaseRepository;
import com.cinx.learning.lab.domain.LabWorkspaceRepository;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.List;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class LabCourseDeletionTest {
    private final LabLessonRepository labs = mock(LabLessonRepository.class);
    private final LabReleaseRepository releases = mock(LabReleaseRepository.class);
    private final LabAttemptRepository attempts = mock(LabAttemptRepository.class);
    private final LabWorkspaceRepository workspaces = mock(LabWorkspaceRepository.class);
    private final LabCourseDeletion hook = new LabCourseDeletion(labs, releases, attempts, workspaces);

    @Test
    void aDeletedCourseTakesItsLabsAlongChildrenFirst() {
        List<String> lessons = List.of("lesson-stable-1", "lesson-stable-2");

        hook.onCourseDeleted("c1", lessons);

        InOrder order = inOrder(attempts, workspaces, releases, labs);
        order.verify(attempts).deleteByLessonIds(lessons);
        order.verify(workspaces).deleteByLessonIds(lessons);
        order.verify(releases).deleteByLessonIds(lessons);
        order.verify(labs).deleteByLessonIds(lessons);
    }

    @Test
    void aCourseWithoutLessonsTouchesNothing() {
        hook.onCourseDeleted("c1", List.of());

        verifyNoInteractions(labs, releases, attempts, workspaces);
    }
}
