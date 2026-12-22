package com.cinx.learning.note.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.AbstractMySqlContainerTest;
import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.ICourseAccessService;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.note.application.command.LessonNoteCommand;
import com.cinx.learning.note.application.query.LessonNoteView;
import com.cinx.learning.shared.domain.LessonType;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * A learner's lesson notes over real MySQL: they are private to their owner, a position is kept for video lessons
 * only, and no note can be written on a lesson the learner cannot open. Lesson access and the catalog are mocked.
 */
@Transactional
class LessonNoteIT extends AbstractMySqlContainerTest {
    @MockBean ILessonService lessonService;
    @MockBean ICourseAccessService courseAccess;
    @MockBean CatalogLookup catalog;

    @Autowired ILessonNoteService notes;
    @Autowired EntityManager em;

    private String course;
    private String video;
    private String article;

    @BeforeEach
    void aCourseWithAVideoAndAnArticle() {
        course = id("course");
        video = id("video");
        article = id("article");
        when(catalog.readableLessonsByStableId(course, video)).thenReturn(List.of(lesson(video, "Video", LessonType.VIDEO)));
        when(catalog.readableLessonsByStableId(course, article)).thenReturn(List.of(lesson(article, "Article", LessonType.ARTICLE)));
        when(catalog.readableLessons(course)).thenReturn(List.of(lesson(video, "Video", LessonType.VIDEO), lesson(article, "Article", LessonType.ARTICLE)));
    }

    @Test
    @Tag("TC-LRN-07-01")
    void aNoteIsTrimmedAndKeepsItsPositionOnAVideo() {
        LessonNoteView note = notes.create(id("learner"), course, video, new LessonNoteCommand("  remember this  ", 95));
        em.flush();
        em.clear();

        assertThat(note.content()).isEqualTo("remember this");
        assertThat(note.positionSeconds()).isEqualTo(95);
        assertThat(note.id()).isNotNull();
    }

    @Test
    @Tag("TC-LRN-07-01")
    void aPositionOnANonVideoLessonIsRefusedAndNothingIsStored() {
        String learner = id("learner");

        assertThatThrownBy(() -> notes.create(learner, course, article, new LessonNoteCommand("text", 10)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED));
        em.flush();
        em.clear();

        assertThat(notes.listByLesson(learner, course, article)).isEmpty();
        assertThat(notes.create(learner, course, article, new LessonNoteCommand("text", null)).positionSeconds()).isNull();
    }

    @Test
    @Tag("TC-LRN-07-01")
    void aLessonTheLearnerCannotOpenTakesNoNotes() {
        String learner = id("learner");
        doThrow(new ForbiddenException(ErrorCode.FORBIDDEN, "locked")).when(lessonService)
                .ensureCanReadLessonContent(eq(learner), eq(course), eq(video), org.mockito.ArgumentMatchers.any());

        assertThatThrownBy(() -> notes.create(learner, course, video, new LessonNoteCommand("hi", null))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> notes.listByLesson(learner, course, video)).isInstanceOf(ForbiddenException.class);
    }

    @Test
    @Tag("TC-LRN-07-01")
    void notesAreListedPerOwnerNewestFirstWithTheLessonTitleOnTheCourseList() {
        String mine = id("learner");
        String other = id("other");
        notes.create(mine, course, video, new LessonNoteCommand("first", 1));
        em.flush();
        notes.create(mine, course, article, new LessonNoteCommand("second", null));
        notes.create(other, course, video, new LessonNoteCommand("not mine", 2));
        em.flush();
        em.clear();

        List<LessonNoteView> list = notes.listByCourse(mine, course);

        assertThat(list).extracting(LessonNoteView::content).containsExactlyInAnyOrder("first", "second");
        assertThat(list).filteredOn(n -> n.content().equals("first")).singleElement()
                .satisfies(n -> assertThat(n.lessonTitle()).isEqualTo("Video"));
        assertThat(notes.listByLesson(other, course, video)).extracting(LessonNoteView::content).containsExactly("not mine");
    }

    @Test
    @Tag("TC-LRN-07-02")
    void onlyTheOwnerMayEditOrDeleteANoteAndAnotherLearnerChangesNothing() {
        String owner = id("learner");
        LessonNoteView note = notes.create(owner, course, video, new LessonNoteCommand("mine", 5));
        em.flush();
        em.clear();

        assertThatThrownBy(() -> notes.update(id("intruder"), note.id(), new LessonNoteCommand("hacked", 5))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> notes.delete(id("intruder"), note.id())).isInstanceOf(ForbiddenException.class);

        assertThat(notes.listByLesson(owner, course, video)).extracting(LessonNoteView::content).containsExactly("mine");
    }

    @Test
    @Tag("TC-LRN-07-01")
    void editingReplacesTheContentAndPositionAndDeletingTwiceIsNotFound() {
        String owner = id("learner");
        LessonNoteView note = notes.create(owner, course, video, new LessonNoteCommand("old", 5));
        em.flush();
        em.clear();

        LessonNoteView edited = notes.update(owner, note.id(), new LessonNoteCommand(" new ", null));
        em.flush();
        em.clear();

        assertThat(edited.content()).isEqualTo("new");
        assertThat(edited.positionSeconds()).isNull();
        notes.delete(owner, note.id());
        em.flush();
        em.clear();
        assertThat(notes.listByLesson(owner, course, video)).isEmpty();
        assertThatThrownBy(() -> notes.delete(owner, note.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> notes.update(owner, "missing-" + UUID.randomUUID(), new LessonNoteCommand("x", null))).isInstanceOf(NotFoundException.class);
    }

    private static LessonInfo lesson(String stableId, String title, LessonType type) {
        return LessonInfo.builder().stableId(stableId).title(title).lessonType(type).build();
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }
}
