package com.cinx.learning.catalog.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

interface CategoryJpaRepository extends JpaRepository<CategoryJpaEntity, String> {
    Optional<CategoryJpaEntity> findByName(String name);

    @Query("SELECT COUNT(c) > 0 FROM Course c WHERE c.category.id = :id")
    boolean usedByCourses(@Param("id") String id);

    @Query("SELECT COUNT(d) > 0 FROM CourseDraft d WHERE d.category.id = :id")
    boolean usedByDrafts(@Param("id") String id);
}

