package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.LessonStyleSource;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity(name = "CourseLessonStyle")
@Table(name = "course_lesson_style")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
class CourseLessonStyleJpaEntity {
    @Id @Column(nullable = false) private String courseId;
    @Column(nullable = false) private int version;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private LessonStyleSource source;
    @Column(nullable = false, columnDefinition = "JSON") private String specJson;
    private String templateId;
    @Column(nullable = false) private String updatedBy;
    @Column(nullable = false) private LocalDateTime createdAt;
    @Column(nullable = false) private LocalDateTime updatedAt;
}
