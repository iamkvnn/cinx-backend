package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseRepository;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabReviewStatus;
import com.cinx.learning.shared.infrastructure.persistence.Pages;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class LabReleaseRepositoryAdapter implements LabReleaseRepository {
    private final LabReleaseJpaRepository jpa;
    private final LabReleasePersistenceMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public Optional<LabRelease> findById(String id) {
        return jpa.findById(id).map(mapper::toDomain);
    }

    @Override
    @Transactional
    public Optional<LabRelease> findByIdForUpdate(String id) {
        return jpa.findByIdForUpdate(id).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabRelease> findByLessonIdAndStatusIn(String lessonId, Collection<LabReleaseStatus> statuses) {
        return jpa.findByLessonIdAndStatusInOrderByNumberDesc(lessonId, statuses).stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LabRelease> findLatestByContentHash(String lessonId, String contentHash) {
        return jpa.findFirstByLessonIdAndContentHashOrderByNumberDesc(lessonId, contentHash).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LabRelease> findLatest(String lessonId) {
        return jpa.findFirstByLessonIdOrderByNumberDesc(lessonId).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LabRelease> findLatestChecked(String lessonId) {
        return jpa.findFirstByLessonIdAndValidationIsNotNullOrderByNumberDesc(lessonId).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LabRelease> findPublished(String lessonId) {
        return jpa.findFirstByLessonIdAndStatusOrderByNumberDesc(lessonId, LabReleaseStatus.PUBLISHED).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabRelease> findByLessonIdAndReviewStatusIn(String lessonId, Collection<LabReviewStatus> statuses) {
        return jpa.findByLessonIdAndReviewStatusInOrderByNumberDesc(lessonId, statuses).stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<LabRelease> findByReviewStatus(LabReviewStatus status, PageQuery page) {
        Sort.Direction direction = status == LabReviewStatus.PENDING_REVIEW ? Sort.Direction.ASC : Sort.Direction.DESC;
        var request = PageRequest.of(Math.max(0, page.page() - 1), Math.max(1, page.size()), Sort.by(direction, "reviewSubmittedAt").and(Sort.by(direction, "createdAt")));
        return Pages.result(jpa.findByReviewStatus(status, request), page, mapper::toDomain);
    }

    /** Inserts a new release, or writes the changes onto the stored row and leaves the lock version to the store. */
    @Override
    @Transactional
    public LabRelease save(LabRelease release) {
        LabReleaseJpaEntity stored = release.getId() == null ? null : jpa.findById(release.getId()).orElse(null);
        if (stored == null) {
            return mapper.toDomain(jpa.save(mapper.toEntity(release)));
        }
        mapper.update(stored, release);
        return mapper.toDomain(jpa.save(stored));
    }

    @Override
    @Transactional
    public void deleteByLessonIds(Collection<String> lessonIds) {
        if (!lessonIds.isEmpty()) {
            jpa.deleteByLessonIdIn(lessonIds);
        }
    }
}
