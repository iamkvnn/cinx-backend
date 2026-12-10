package com.cinx.learning.catalog.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface CourseLessonStyleJpaRepository extends JpaRepository<CourseLessonStyleJpaEntity, String> {
    boolean existsByTemplateId(String templateId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from CourseLessonStyle s where s.courseId = :courseId")
    Optional<CourseLessonStyleJpaEntity> findForUpdate(String courseId);
}
