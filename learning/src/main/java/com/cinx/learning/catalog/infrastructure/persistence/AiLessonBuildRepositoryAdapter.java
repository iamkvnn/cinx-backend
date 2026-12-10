package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.AiBuildStatus;
import com.cinx.learning.catalog.domain.AiLessonBuild;
import com.cinx.learning.catalog.domain.AiLessonBuildRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class AiLessonBuildRepositoryAdapter implements AiLessonBuildRepository {
    private final AiLessonBuildJpaRepository jpa;
    private final AiLessonBuildPersistenceMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public Optional<AiLessonBuild> findById(String id) {
        return jpa.findById(id).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AiLessonBuild> findByIdAndLessonId(String id, String lessonId) {
        return jpa.findByIdAndLessonId(id, lessonId).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AiLessonBuild> findByLessonIdOrderByCreatedAtDesc(String lessonId) {
        return jpa.findByLessonIdOrderByCreatedAtDesc(lessonId).stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<AiLessonBuild> findAttachedByCourseId(String courseId) {
        return jpa.findAttachedByCourseId(courseId).stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean existsByLessonIdAndStatusIn(String lessonId, List<AiBuildStatus> statuses) {
        return jpa.existsByLessonIdAndStatusIn(lessonId, statuses);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AiLessonBuild> findFinishedBefore(List<AiBuildStatus> statuses, LocalDateTime cutoff, int limit) {
        return jpa.findFinishedBefore(statuses, cutoff, PageRequest.of(0, limit)).stream().map(mapper::toDomain).toList();
    }

    @Override
    public List<AiLessonBuild> findIdleSince(List<AiBuildStatus> statuses, LocalDateTime cutoff, int limit) {
        return jpa.findIdleSince(statuses, cutoff, PageRequest.of(0, limit)).stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional
    public AiLessonBuild save(AiLessonBuild build) {
        AiLessonBuildJpaEntity stored = build.getId() == null ? null : jpa.findById(build.getId()).orElse(null);
        if (stored == null) {
            return mapper.toDomain(jpa.saveAndFlush(mapper.toEntity(build)));
        }
        mapper.update(stored, build);
        return mapper.toDomain(jpa.saveAndFlush(stored));
    }

    @Override
    @Transactional
    public void deleteAll(Iterable<AiLessonBuild> builds) {
        builds.forEach(build -> {
            if (build.getId() != null) {
                jpa.deleteById(build.getId());
            }
        });
    }
}
