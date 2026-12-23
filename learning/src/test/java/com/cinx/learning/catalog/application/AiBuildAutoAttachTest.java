package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.command.AttachAiLessonBuildCommand;
import com.cinx.learning.catalog.domain.AiBuildKind;
import com.cinx.learning.catalog.domain.AiBuildStatus;
import com.cinx.learning.catalog.domain.AiLessonBuild;
import com.cinx.learning.catalog.domain.AiLessonBuildRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiBuildAutoAttachTest {
    @Mock
    private AiLessonBuildRepository builds;
    @Mock
    private IAiLessonBuildService service;
    @Mock
    private PlatformTransactionManager manager;
    @InjectMocks
    private AiBuildAutoAttach autoAttach;

    private static AiLessonBuild build(AiBuildStatus status, boolean attachWhenReady) {
        AiLessonBuild build = AiLessonBuild.builder().courseId("c1").lessonId("l1").kind(AiBuildKind.VIDEO).status(status)
                .attachWhenReady(attachWhenReady).createdBy("author-1").build();
        build.setId("b1");
        return build;
    }

    @Test
    void attachesAFinishedVideoItsAuthorAskedFor() {
        when(builds.findById("b1")).thenReturn(Optional.of(build(AiBuildStatus.READY, true)));

        autoAttach.onRendered(new AiBuildRenderedEvent("b1"));

        verify(service).attach(eq("author-1"), eq("c1"), eq("l1"), eq("b1"), any(AttachAiLessonBuildCommand.class));
    }

    @Test
    void leavesEveryOtherBuildAlone() {
        when(builds.findById("b1")).thenReturn(Optional.empty(), Optional.of(build(AiBuildStatus.READY, false)),
                Optional.of(build(AiBuildStatus.FAILED, true)));

        for (int i = 0; i < 3; i++) autoAttach.onRendered(new AiBuildRenderedEvent("b1"));

        verifyNoInteractions(service);
    }

    @Test
    void aRefusedAttachLeavesTheBuildForTheAuthor() {
        AiLessonBuild build = build(AiBuildStatus.READY, true);
        when(builds.findById("b1")).thenReturn(Optional.of(build));
        doThrow(new IllegalStateException("course under review")).when(service).attach(any(), any(), any(), any(), any());

        autoAttach.onRendered(new AiBuildRenderedEvent("b1"));

        assertThat(build.isAttachWhenReady()).isFalse();
        verify(builds).save(build);
    }
}
