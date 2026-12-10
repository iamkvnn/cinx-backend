package com.cinx.learning.catalog.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

interface InstructorVoiceJpaRepository extends JpaRepository<InstructorVoiceJpaEntity, String> {
    Optional<InstructorVoiceJpaEntity> findBySampleBuildId(String sampleBuildId);
}
