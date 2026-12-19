package com.cinx.reporting.reporting.infrastructure.persistence;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** The latest title of a course, so a ranking can name it. */
@Entity
@Table(name = "course_title_projection")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class CourseTitleProjection {
    @Id
    private String courseId;
    private String title;
    private LocalDateTime updatedAt;
}
