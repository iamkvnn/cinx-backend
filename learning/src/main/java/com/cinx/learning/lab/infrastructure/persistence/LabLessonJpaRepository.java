package com.cinx.learning.lab.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
interface LabLessonJpaRepository extends JpaRepository<LabLessonJpaEntity, String> {
}
