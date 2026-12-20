package com.cinx.learning.note.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.ICourseAccessService;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.note.application.command.LessonNoteCommand;
import com.cinx.learning.note.domain.LessonNote;
import com.cinx.learning.note.domain.LessonNoteRepository;
import com.cinx.learning.shared.domain.LessonType;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LessonNoteServiceTest {
    @Mock
    private CatalogLookup catalogLookup;
    @Mock
    private LessonNoteRepository noteRepository;
    @Mock
    private ILessonService lessonService;
    @Mock
    private ICourseAccessService courseAccessService;

    @InjectMocks
    private LessonNoteService service;

    @Test
    @Tag("TC-LRN-07-01")
    void aNoteIsSavedTrimmedAndKeepsItsPositionOnlyOnAVideo() {
        when(noteRepository.save(any(LessonNote.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(catalogLookup.readableLessonsByStableId("c1", "v1")).thenReturn(List.of(lesson("v1", LessonType.VIDEO)));
        when(catalogLookup.readableLessonsByStableId("c1", "r1")).thenReturn(List.of(lesson("r1", LessonType.ARTICLE)));

        service.create("u", "c1", "v1", new LessonNoteCommand("  mốc quan trọng  ", 42));

        ArgumentCaptor<LessonNote> saved = ArgumentCaptor.forClass(LessonNote.class);
        verify(noteRepository).save(saved.capture());
        assertThat(saved.getValue().getContent()).isEqualTo("mốc quan trọng");
        assertThat(saved.getValue().getPositionSeconds()).isEqualTo(42);
        assertThat(saved.getValue().getUserId()).isEqualTo("u");
        assertThat(saved.getValue().getLessonId()).isEqualTo("v1");

        assertThatThrownBy(() -> service.create("u", "c1", "r1", new LessonNoteCommand("x", 42)))
                .isInstanceOfSatisfying(BadRequestException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED));
        verify(noteRepository, times(1)).save(any(LessonNote.class));
    }

    @Test
    @Tag("TC-LRN-07-02")
    void onlyTheOwnerMayEditOrDeleteANote() {
        LessonNote note = LessonNote.builder().userId("owner").courseId("c1").lessonId("v1").content("a").build();
        note.setId("n1");
        when(noteRepository.findById("n1")).thenReturn(Optional.of(note));

        assertThatThrownBy(() -> service.update("other", "n1", new LessonNoteCommand("b", null)))
                .isInstanceOfSatisfying(ForbiddenException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_RESOURCE_OWNER));
        assertThatThrownBy(() -> service.delete("other", "n1"))
                .isInstanceOfSatisfying(ForbiddenException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_RESOURCE_OWNER));
        verify(noteRepository, never()).save(any(LessonNote.class));
        verify(noteRepository, never()).delete(any(LessonNote.class));
    }

    private static LessonInfo lesson(String stableId, LessonType type) {
        return LessonInfo.builder().stableId(stableId).lessonType(type).sectionId("s1").build();
    }
}
