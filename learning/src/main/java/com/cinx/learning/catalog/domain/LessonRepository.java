package com.cinx.learning.catalog.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Port: where Lesson rows are stored. */
public interface LessonRepository {
    /** The readable (published or archived) lessons with these stable ids, with section and course fetched. */
    List<Lesson> findReadableByStableIdIn(java.util.Collection<String> stableIds);

    /** The lesson with this stable id whatever the state of its course: published, archived, a draft, or never published. */
    Optional<LessonPlace> findPlaceByStableId(String stableId);

    Optional<Lesson> findBySectionAndStableId(String sectionId, String stableId);

    List<Lesson> findByCourseAndStableId(String courseId, String stableId);

    List<Lesson> findReadableByCourseAndStableId(String courseId, String stableId);

    List<Lesson> findPublishedByCourse(String courseId);

    /** The published lessons of each course, by course id and in curriculum order, in one query. */
    java.util.Map<String, List<Lesson>> findPublishedByCourseIn(java.util.Collection<String> courseIds);

    /** Ids of the PUBLISHED courses whose published curriculum holds this lesson (draft-only copies are left out). */
    List<String> findPublishedCourseIdsByStableId(String stableId);

    /** Every copy of this lesson, draft or published, with its course: names a lesson outside a request. */
    List<LessonPlacement> findPlacementsByStableId(String stableId);

    List<Lesson> findEnrolledReadableByCourse(String courseId);

    /** Readable lessons of several courses, sections and courses fetched, in curriculum order within each course. */
    List<Lesson> findEnrolledReadableByCourseIn(java.util.Collection<String> courseIds);

    List<Lesson> findByDraft(String draftId);

    List<Lesson> findBySectionIdsForUpdate(List<String> sectionIds);

    /** The highest order index in the section, 0 when it has no lesson; reads without locking. */
    int maxOrderIndexOfSection(String sectionId);

    Optional<Lesson> findDraftLessonForUpdate(String draftId, String stableId);

    boolean isAccessibleByInstructor(String lessonId, String userId);

    List<Lesson> findDraftByDraft(String draftId);

    /** The lessons of each draft, by draft id and in curriculum order, in one query. */
    java.util.Map<String, List<Lesson>> findDraftByDraftIn(java.util.Collection<String> draftIds);

    void delete(Lesson entity);

    void deleteAll(Iterable<Lesson> entities);

    Lesson save(Lesson entity);

    List<Lesson> saveAll(Iterable<Lesson> entities);
}
