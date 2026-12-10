package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class LabLessonRepositoryAdapter implements LabLessonRepository {
    private final LabLessonJpaRepository jpa;
    private final LabLessonPersistenceMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public Optional<LabLesson> findById(String lessonId) {
        return jpa.findById(lessonId).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabLesson> findAllByIds(Collection<String> lessonIds) {
        return lessonIds.isEmpty() ? List.of() : jpa.findAllById(lessonIds).stream().map(mapper::toDomain).toList();
    }

    /** Inserts a new lab, or writes the changes and the whole child sets onto the stored row. */
    @Override
    @Transactional
    public LabLesson save(LabLesson lab) {
        LabLessonJpaEntity stored = jpa.findById(lab.getLessonId()).orElse(null);
        if (stored == null) {
            LabLessonJpaEntity created = mapper.toEntity(lab);
            created.setVersion(null);
            return mapper.toDomain(jpa.saveAndFlush(created));
        }
        mapper.update(stored, lab);
        return mapper.toDomain(jpa.saveAndFlush(stored));
    }

    @Override
    @Transactional
    public void deleteByLessonIds(Collection<String> lessonIds) {
        if (!lessonIds.isEmpty()) {
            jpa.deleteAllById(lessonIds);
        }
    }
}
