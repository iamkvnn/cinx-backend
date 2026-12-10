package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.CourseLessonStyle;
import com.cinx.learning.catalog.domain.CourseLessonStyleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Component
@RequiredArgsConstructor
class CourseLessonStyleRepositoryAdapter implements CourseLessonStyleRepository {
    private final CourseLessonStyleJpaRepository jpa;
    private final CourseLessonStylePersistenceMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public Optional<CourseLessonStyle> findByCourseId(String courseId) {
        return jpa.findById(courseId).map(mapper::toDomain);
    }

    @Override
    @Transactional
    public Optional<CourseLessonStyle> findByCourseIdForUpdate(String courseId) {
        return jpa.findForUpdate(courseId).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean existsByTemplateId(String templateId) {
        return jpa.existsByTemplateId(templateId);
    }

    @Override
    @Transactional
    public CourseLessonStyle save(CourseLessonStyle style) {
        return mapper.toDomain(jpa.saveAndFlush(mapper.toEntity(style)));
    }
}
