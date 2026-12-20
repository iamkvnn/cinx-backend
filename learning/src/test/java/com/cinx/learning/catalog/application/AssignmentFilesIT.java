package com.cinx.learning.catalog.application;

import com.cinx.learning.AbstractMySqlContainerTest;
import com.cinx.learning.catalog.application.command.CreateAssignmentLessonCommand;
import com.cinx.learning.catalog.application.command.UpdateAssignmentLessonCommand;
import com.cinx.learning.catalog.application.mapper.AssignmentMapper;
import com.cinx.learning.catalog.domain.AssignmentAttachment;
import com.cinx.learning.catalog.domain.AssignmentLessonRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class AssignmentFilesIT extends AbstractMySqlContainerTest {
    @Autowired AssignmentLessonRepository repository;
    @Autowired AssignmentMapper mapper;
    @Autowired EntityManager em;

    @Test
    @Transactional
    void deletingFilesAndSavingLongBriefsSurvivesReload() {
        var service = new AssignmentService(repository, mapper, mock(ILessonService.class));
        var create = new CreateAssignmentLessonCommand();
        create.setDescription("x".repeat(1000));
        var first = new CreateAssignmentLessonCommand.AttachmentDto();
        first.setFileKey("one");
        var second = new CreateAssignmentLessonCommand.AttachmentDto();
        second.setFileKey("two");
        create.setAttachments(List.of(first, second));
        service.createAssignment("teacher", "course", "lesson", create);
        assertThat(reload()).hasSize(2);

        var update = new UpdateAssignmentLessonCommand();
        var keep = new UpdateAssignmentLessonCommand.AttachmentDto();
        keep.setFileKey("two");
        update.setAttachments(List.of(keep));
        service.updateAssignment("teacher", "course", "lesson", update);
        assertThat(reload()).extracting(AssignmentAttachment::getFileKey).containsExactly("two");
        var add = new UpdateAssignmentLessonCommand.AttachmentDto();
        add.setFileKey("three");
        update.setAttachments(List.of(keep, add));
        service.updateAssignment("teacher", "course", "lesson", update);
        assertThat(reload()).extracting(AssignmentAttachment::getFileKey).containsExactlyInAnyOrder("two", "three");
        update.setAttachments(List.of());
        service.updateAssignment("teacher", "course", "lesson", update);
        assertThat(reload()).isEmpty();
    }

    private List<AssignmentAttachment> reload() {
        em.flush();
        em.clear();
        var lesson = repository.findByLessonId("lesson").orElseThrow();
        assertThat(lesson.getDescription()).hasSize(1000);
        return lesson.getAttachments();
    }
}
