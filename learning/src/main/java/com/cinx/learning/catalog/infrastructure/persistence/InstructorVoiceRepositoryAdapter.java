package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.InstructorVoice;
import com.cinx.learning.catalog.domain.InstructorVoiceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Component
@RequiredArgsConstructor
class InstructorVoiceRepositoryAdapter implements InstructorVoiceRepository {
    private final InstructorVoiceJpaRepository jpa;
    private final InstructorVoicePersistenceMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public Optional<InstructorVoice> findByUserId(String userId) {
        return jpa.findById(userId).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<InstructorVoice> findBySampleBuildId(String sampleBuildId) {
        return jpa.findBySampleBuildId(sampleBuildId).map(mapper::toDomain);
    }

    @Override
    @Transactional
    public InstructorVoice save(InstructorVoice voice) {
        return mapper.toDomain(jpa.saveAndFlush(mapper.toEntity(voice)));
    }

    @Override
    @Transactional
    public void deleteByUserId(String userId) {
        jpa.deleteById(userId);
        jpa.flush();
    }
}
