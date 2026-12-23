# Lesson ids: the row id and the stable id

A lesson has two ids, and mixing them fails silently.

- **Row id** (`lesson.id`, `LessonInfo.getId()`): one row per course version. Publishing a new version makes new
  rows, so this id changes.
- **Stable id** (`lesson.stable_id`, `LessonInfo.getStableId()`): the same lesson across versions. Everything that
  must survive a new version keys on it: `video_lesson.lesson_id`, progress, learning-path items, and the `lessonId`
  in URLs and in internal endpoints such as `/internal/courses/{courseId}/lessons/{lessonId}/lecture-video`.

## What goes wrong

Looking up `video_lesson` (or progress) with row ids finds nothing and raises no error: the result is just empty.
A list of a course's videos built that way is always empty in real data.

Tests hide it when a fixture gives a lesson the same row id and stable id. Give them different values
(`EnrolledVideoLessonServiceTest` › `lesson`).

## Where to look

- Lookups by stable id: `CatalogLookup.readableLessonsByStableIds`, `readableLessonsByStableId`.
- A caller keyed correctly: `learningpath/application/LearningPathItemEnricher.java`.
- `enrollment/application/EnrolledVideoLessonService.java` (lessons a zone host or club owner can lecture from).
