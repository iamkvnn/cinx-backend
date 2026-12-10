package com.cinx.learning.catalog.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

interface InstructorBrandTemplateJpaRepository extends JpaRepository<InstructorBrandTemplateJpaEntity, String> {
    List<InstructorBrandTemplateJpaEntity> findByUserIdOrderByCreatedAtAsc(String userId);

    long countByUserId(String userId);
}
