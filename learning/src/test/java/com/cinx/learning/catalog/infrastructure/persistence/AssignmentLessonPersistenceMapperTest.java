package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.AssignmentLesson;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;

class AssignmentLessonPersistenceMapperTest {
    private final AssignmentLessonPersistenceMapper mapper =
            new AssignmentLessonPersistenceMapperImpl(new AssignmentAttachmentPersistenceMapperImpl(mock(CatalogEntityRefs.class)));

    @Test
    void anAssignmentWithoutAttachmentsMapsToAnEntity() {
        AssignmentLesson lesson = AssignmentLesson.builder().lessonId("l1").description("Submit a ZIP").build();
        lesson.setAttachments(null);

        assertThatCode(() -> mapper.toEntity(lesson)).doesNotThrowAnyException();
        assertThat(mapper.toEntity(lesson).getDescription()).isEqualTo("Submit a ZIP");
    }
}
