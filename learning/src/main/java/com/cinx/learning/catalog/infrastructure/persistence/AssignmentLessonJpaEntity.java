package com.cinx.learning.catalog.infrastructure.persistence;

import jakarta.persistence.*;
import lombok.*;

import java.util.List;

@Entity(name = "AssignmentLesson")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AssignmentLessonJpaEntity {
    @Id
    private String lessonId;
    @Column(columnDefinition = "TEXT")
    private String description;

    @OneToMany(mappedBy = "assignmentLesson", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<AssignmentAttachmentJpaEntity> attachments;
}

