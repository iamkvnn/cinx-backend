package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabWorkspace;
import com.cinx.learning.lab.domain.LabWorkspaceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class LabWorkspaceRepositoryAdapter implements LabWorkspaceRepository {
    private final LabWorkspaceJpaRepository jpa;
    private final LabWorkspacePersistenceMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public Optional<LabWorkspace> find(String userId, String lessonId, String runtimeId) {
        return jpa.findById(new LabWorkspaceJpaEntity.Key(userId, lessonId, runtimeId)).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabWorkspace> findByUserIdAndLessonId(String userId, String lessonId) {
        return jpa.findByUserIdAndLessonId(userId, lessonId).stream().map(mapper::toDomain).toList();
    }

    /** The row has no lock version: the last autosave wins. */
    @Override
    @Transactional
    public LabWorkspace save(LabWorkspace workspace) {
        return mapper.toDomain(jpa.save(mapper.toEntity(workspace)));
    }

    @Override
    @Transactional
    public void deleteByLessonIds(Collection<String> lessonIds) {
        if (!lessonIds.isEmpty()) {
            jpa.deleteByLessonIdIn(lessonIds);
        }
    }
}
