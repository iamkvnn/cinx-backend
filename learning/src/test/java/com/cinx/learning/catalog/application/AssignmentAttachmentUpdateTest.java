package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.command.UpdateAssignmentLessonCommand;
import com.cinx.learning.catalog.application.mapper.AssignmentMapperImpl;
import com.cinx.learning.catalog.domain.AssignmentAttachment;
import com.cinx.learning.catalog.domain.AssignmentLesson;
import com.cinx.learning.catalog.domain.AssignmentLessonRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AssignmentAttachmentUpdateTest {
    @Test
    void repeatedEditsKeepRowIdsAndRemovingTheLastFileClearsTheList() {
        var repo = mock(AssignmentLessonRepository.class);
        var service = new AssignmentService(repo, new AssignmentMapperImpl(), mock(ILessonService.class));
        var lesson = AssignmentLesson.builder().lessonId("lesson").description("original").build();
        lesson.getAttachments().add(AssignmentAttachment.builder().id("1").fileKey("a").build());
        lesson.getAttachments().add(AssignmentAttachment.builder().id("2").fileKey("b").build());
        when(repo.findByLessonId("lesson")).thenReturn(Optional.of(lesson));
        var update = new UpdateAssignmentLessonCommand();
        var keep = new UpdateAssignmentLessonCommand.AttachmentDto();
        keep.setFileKey("b");
        update.setAttachments(List.of(keep, keep));
        service.updateAssignment("teacher", "course", "lesson", update);
        assertThat(lesson.getDescription()).isEqualTo("original");
        assertThat(lesson.getAttachments()).extracting(AssignmentAttachment::getId).containsExactly("2");

        update.setAttachments(null);
        update.setDescription("x".repeat(1000));
        service.updateAssignment("teacher", "course", "lesson", update);
        assertThat(lesson.getAttachments()).extracting(AssignmentAttachment::getId).containsExactly("2");
        assertThat(lesson.getDescription()).hasSize(1000);

        update.setAttachments(List.of());
        service.updateAssignment("teacher", "course", "lesson", update);
        assertThat(lesson.getAttachments()).isEmpty();
        verify(repo, times(3)).save(lesson);
    }
}
