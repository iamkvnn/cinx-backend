package com.cinx.learning.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.cinx.common.exception.AlreadyExistException;
import com.cinx.common.exception.BadRequestException;
import com.cinx.learning.AbstractMySqlContainerTest;
import com.cinx.learning.catalog.application.command.CreateLessonCommand;
import com.cinx.learning.catalog.application.command.CreateSectionCommand;
import com.cinx.learning.catalog.application.command.CreateSubtitleTrackCommand;
import com.cinx.learning.catalog.application.command.UpdateSubtitleContentCommand;
import com.cinx.learning.catalog.application.command.UpdateSubtitleTrackCommand;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.catalog.domain.SubtitleSource;
import com.cinx.learning.catalog.domain.SubtitleTrack;
import com.cinx.learning.catalog.domain.SubtitleTrackRepository;
import com.cinx.learning.catalog.domain.VideoLesson;
import com.cinx.learning.catalog.domain.VideoLessonRepository;
import com.cinx.learning.shared.domain.CourseStatus;
import com.cinx.learning.shared.domain.LessonType;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * The subtitle tracks of a video lesson on real MySQL: one track per language, exactly one default, and what a delete or
 * an edit leaves behind. The object store is replaced by a map; everything else is real.
 */
@Transactional
class SubtitleTrackIT extends AbstractMySqlContainerTest {
    private static final String VTT = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHello\n";

    @Autowired CourseRepository courses;
    @Autowired ICourseDraftService drafts;
    @Autowired ISectionService sections;
    @Autowired ILessonService lessons;
    @Autowired VideoLessonRepository videos;
    @Autowired ISubtitleTrackService subtitles;
    @Autowired SubtitleTrackRepository tracks;
    @Autowired EntityManager em;

    private final Map<String, String> objects = new HashMap<>();
    private String teacher;
    private String courseId;
    private String lessonId;

    @BeforeEach
    void aVideoLessonAndAnObjectStore() {
        when(storage.readTextObject(anyString())).thenAnswer(call -> objects.getOrDefault(call.getArgument(0), VTT));
        when(storage.publicUrl(anyString())).thenAnswer(call -> "https://s3.test/" + call.getArgument(0));
        doAnswer(call -> objects.put(call.getArgument(0), call.getArgument(1))).when(storage)
                .uploadTextFile(anyString(), anyString(), anyString());

        teacher = "teacher-" + UUID.randomUUID();
        Course course = new Course();
        course.setTitle("subtitles-" + UUID.randomUUID());
        course.setDescription("subtitles");
        course.setStatus(CourseStatus.DRAFT);
        course.setPrice(new BigDecimal("100000"));
        course.setDuration(30L);
        course.setHasCertificate(false);
        course.setInstructorId(teacher);
        course = courses.save(course);
        courseId = course.getId();
        drafts.getOrCreateDraft(course);
        String section = sections.createSection(teacher, courseId, new CreateSectionCommand("S", null, 10L, false)).id();
        lessonId = lessons.createLesson(teacher, courseId, section,
                new CreateLessonCommand("video", 5L, LessonType.VIDEO, false, null, false)).id();
        videos.save(VideoLesson.builder().lessonId(lessonId).duration(60).build());
        flushAndClear();
    }

    @Test
    @Tag("TC-STU-05-02")
    void theFirstTrackBecomesTheDefaultAndALaterDefaultTakesOverExactlyOnce() {
        var vi = add("vi", "Tieng Viet", null);
        flushAndClear();
        assertThat(tracks.findByVideoLessonLessonIdAndIsDefaultTrue(lessonId)).extracting(SubtitleTrack::getId).containsExactly(vi.id());

        var en = add("en", "English", true);
        flushAndClear();

        assertThat(tracks.findByVideoLessonLessonIdAndIsDefaultTrue(lessonId)).extracting(SubtitleTrack::getId).containsExactly(en.id());
        assertThat(tracks.countByVideoLessonLessonId(lessonId)).isEqualTo(2);
    }

    @Test
    @Tag("TC-STU-05-02")
    void aSecondTrackInTheSameLanguageIsRefusedAndTheFirstIsKept() {
        add("vi", "Tieng Viet", null);
        flushAndClear();

        assertThatThrownBy(() -> add("vi", "Again", null)).isInstanceOf(AlreadyExistException.class);
        flushAndClear();

        assertThat(tracks.countByVideoLessonLessonId(lessonId)).isEqualTo(1);
        assertThat(tracks.findByVideoLessonLessonIdAndLanguageCode(lessonId, "vi").orElseThrow().getDisplayName()).isEqualTo("Tieng Viet");
    }

    @Test
    @Tag("TC-STU-05-02")
    void aFileThatIsNotASubtitleOrIsEmptyIsRefusedAndNothingIsStored() {
        assertThatThrownBy(() -> subtitles.createSubtitle(teacher, courseId, lessonId,
                new CreateSubtitleTrackCommand("vi", "Bad size", "key-1", "a.vtt", "text/vtt", 0L, null)))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> subtitles.createSubtitle(teacher, courseId, lessonId,
                new CreateSubtitleTrackCommand("vi", "Bad type", "key-2", "a.exe", "application/octet-stream", 10L, null)))
                .isInstanceOf(BadRequestException.class);
        flushAndClear();

        assertThat(tracks.countByVideoLessonLessonId(lessonId)).isZero();
    }

    @Test
    @Tag("TC-STU-05-02")
    void deletingTheDefaultPromotesTheOtherTrackAndDeletingTheLastLeavesNone() {
        var vi = add("vi", "Tieng Viet", null);
        var en = add("en", "English", null);
        flushAndClear();

        subtitles.deleteSubtitle(teacher, courseId, lessonId, vi.id());
        flushAndClear();

        assertThat(tracks.findByVideoLessonLessonIdOrderByIsDefaultDescLanguageCodeAsc(lessonId)).singleElement()
                .satisfies(track -> {
                    assertThat(track.getId()).isEqualTo(en.id());
                    assertThat(track.getIsDefault()).isTrue();
                });

        subtitles.deleteSubtitle(teacher, courseId, lessonId, en.id());
        flushAndClear();
        assertThat(tracks.countByVideoLessonLessonId(lessonId)).isZero();
    }

    @Test
    @Tag("TC-STU-05-02")
    void turningOffTheOnlyDefaultHandsItToAnotherTrack() {
        add("vi", "Tieng Viet", null);
        var en = add("en", "English", null);
        flushAndClear();
        var vi = tracks.findByVideoLessonLessonIdAndLanguageCode(lessonId, "vi").orElseThrow();

        subtitles.updateSubtitle(teacher, courseId, lessonId, vi.getId(),
                new UpdateSubtitleTrackCommand(null, null, null, null, null, false));
        flushAndClear();

        assertThat(tracks.findByVideoLessonLessonIdAndIsDefaultTrue(lessonId)).extracting(SubtitleTrack::getId).containsExactly(en.id());
    }

    @Test
    @Tag("TC-STU-05-02")
    void editingTheTextStoresANewFileKeepsTheOriginalAndDoesNotAddATrack() {
        var vi = add("vi", "Tieng Viet", null);
        flushAndClear();
        String originalKey = tracks.findByIdAndVideoLessonLessonId(vi.id(), lessonId).orElseThrow().getFileKey();

        subtitles.updateSubtitleContent(teacher, courseId, lessonId, vi.id(),
                new UpdateSubtitleContentCommand("WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nXin chao\n", "Tieng Viet (edited)"));
        flushAndClear();

        SubtitleTrack stored = tracks.findByIdAndVideoLessonLessonId(vi.id(), lessonId).orElseThrow();
        assertThat(tracks.countByVideoLessonLessonId(lessonId)).isEqualTo(1);
        assertThat(stored.getFileKey()).isNotEqualTo(originalKey);
        assertThat(stored.getOriginalFileKey()).isEqualTo(originalKey);
        assertThat(stored.getDisplayName()).isEqualTo("Tieng Viet (edited)");
        assertThat(stored.getSource()).isEqualTo(SubtitleSource.MANUAL);
        assertThat(objects.get(stored.getFileKey())).contains("Xin chao");
    }

    @Test
    @Tag("TC-STU-05-02")
    void aTrackThatIsNotWaitingForReviewCannotBeApproved() {
        var vi = add("vi", "Tieng Viet", null);
        flushAndClear();

        assertThatThrownBy(() -> subtitles.approveSubtitle(teacher, courseId, lessonId, vi.id()))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    @Tag("TC-STU-05-02")
    void anotherInstructorCannotAddOrDeleteTracks() {
        var vi = add("vi", "Tieng Viet", null);
        flushAndClear();
        String stranger = "stranger-" + UUID.randomUUID();

        assertThatThrownBy(() -> subtitles.deleteSubtitle(stranger, courseId, lessonId, vi.id()))
                .isInstanceOf(com.cinx.common.exception.ForbiddenException.class);
        assertThatThrownBy(() -> subtitles.createSubtitle(stranger, courseId, lessonId,
                new CreateSubtitleTrackCommand("en", "English", "key-x", "a.vtt", "text/vtt", 10L, null)))
                .isInstanceOf(com.cinx.common.exception.ForbiddenException.class);
        flushAndClear();

        assertThat(List.copyOf(tracks.findByVideoLessonLessonIdOrderByIsDefaultDescLanguageCodeAsc(lessonId))).hasSize(1);
    }

    private com.cinx.learning.catalog.application.query.SubtitleTrackView add(String language, String name, Boolean isDefault) {
        String key = "uploads/" + language + "-" + UUID.randomUUID() + ".vtt";
        objects.put(key, VTT);
        return subtitles.createSubtitle(teacher, courseId, lessonId,
                new CreateSubtitleTrackCommand(language, name, key, language + ".vtt", "text/vtt", (long) VTT.length(), isDefault));
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }
}
