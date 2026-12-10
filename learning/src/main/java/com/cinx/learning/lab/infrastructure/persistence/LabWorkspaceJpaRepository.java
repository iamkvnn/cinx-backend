package com.cinx.learning.lab.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
interface LabWorkspaceJpaRepository extends JpaRepository<LabWorkspaceJpaEntity, LabWorkspaceJpaEntity.Key> {
    List<LabWorkspaceJpaEntity> findByUserIdAndLessonId(String userId, String lessonId);

    @Modifying
    @Query("delete from LabWorkspace w where w.lessonId in :lessonIds")
    void deleteByLessonIdIn(@Param("lessonIds") Collection<String> lessonIds);
}
