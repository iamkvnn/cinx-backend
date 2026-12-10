package com.cinx.learning.instructor.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** One learner of one course as the instructor's learner list shows them. Written by native upserts, read by JPQL. */
@Entity(name = "CourseLearnerRow")
@Table(name = "course_learner_row")
@Getter
@Setter
@NoArgsConstructor
class CourseLearnerRowJpaEntity {
    @Id
    @Column(length = 511)
    private String id;
    @Column(nullable = false)
    private String courseId;
    @Column(nullable = false)
    private String userId;
    private LocalDateTime joinedAt;
    @Column(nullable = false)
    private int progressPercent;
    @Column(nullable = false)
    private int completedItems;
    @Column(nullable = false)
    private int totalItems;
    private Double avgScore;
    private LocalDateTime lastActivityAt;
    @Column(nullable = false)
    private long activeSeconds;
    @Column(nullable = false, length = 20)
    private String certificateState;
    private String certificateRequestId;
    private String name;
    private String nameFolded;
    @Column(length = 1000)
    private String avatarUrl;
    private LocalDateTime nameCheckedAt;
}
