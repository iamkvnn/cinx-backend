package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.InstructorBrandKit;
import com.cinx.learning.catalog.domain.InstructorBrandKitRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Component
@RequiredArgsConstructor
class InstructorBrandKitRepositoryAdapter implements InstructorBrandKitRepository {
    private final InstructorBrandKitJpaRepository jpa;
    private final InstructorBrandKitPersistenceMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public Optional<InstructorBrandKit> findByUserId(String userId) {
        return jpa.findById(userId).map(mapper::toDomain);
    }

    @Override
    @Transactional
    public InstructorBrandKit save(InstructorBrandKit kit) {
        return mapper.toDomain(jpa.saveAndFlush(mapper.toEntity(kit)));
    }
}
