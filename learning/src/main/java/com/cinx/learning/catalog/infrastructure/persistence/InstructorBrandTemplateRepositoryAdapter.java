package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.InstructorBrandTemplate;
import com.cinx.learning.catalog.domain.InstructorBrandTemplateRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class InstructorBrandTemplateRepositoryAdapter implements InstructorBrandTemplateRepository {
    private final InstructorBrandTemplateJpaRepository jpa;
    private final InstructorBrandTemplatePersistenceMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public Optional<InstructorBrandTemplate> findById(String id) {
        return jpa.findById(id).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public List<InstructorBrandTemplate> findByUserId(String userId) {
        return jpa.findByUserIdOrderByCreatedAtAsc(userId).stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public long countByUserId(String userId) {
        return jpa.countByUserId(userId);
    }

    @Override
    @Transactional
    public InstructorBrandTemplate save(InstructorBrandTemplate template) {
        return mapper.toDomain(jpa.saveAndFlush(mapper.toEntity(template)));
    }

    @Override
    @Transactional
    public void deleteById(String id) {
        jpa.deleteById(id);
        jpa.flush();
    }
}
