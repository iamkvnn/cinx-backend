package com.cinx.learning.catalog.infrastructure.persistence;

import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

interface CourseDraftJpaRepository extends JpaRepository<CourseDraftJpaEntity, String> {
    @Query("""
        SELECT d
        FROM CourseDraft d
        JOIN d.course c
        WHERE c.id = :courseId
    """)
    Optional<CourseDraftJpaEntity> findByCourse(@Param("courseId") String courseId);

    @Query("""
        SELECT c.id, d
        FROM CourseDraft d
        JOIN d.course c
        WHERE c.id IN :courseIds
    """)
    List<Object[]> findByCourseIn(@Param("courseIds") Collection<String> courseIds);
}

