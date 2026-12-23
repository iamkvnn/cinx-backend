package com.cinx.learning.catalog.infrastructure.messaging;

import com.cinx.learning.catalog.application.IAiLessonBuildService;
import com.cinx.learning.catalog.application.IInstructorVoiceService;
import com.cinx.learning.catalog.application.command.AiBuildCompletedCommand;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessage;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessageRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RenderBuildEventListenerTest {
    private static final String COMPLETED = """
            {"buildId":"b1","files":[{"role":"video","key":"k/lesson.mp4","contentType":"video/mp4","bytes":10}],
             "durationSeconds":61.5,"rendererVersion":"bundle-7"}""";

    private IAiLessonBuildService builds;
    private IInstructorVoiceService voices;
    private InboxMessageRepository inbox;
    private RenderBuildEventListener listener;

    @BeforeEach
    void setUp() {
        builds = mock(IAiLessonBuildService.class);
        voices = mock(IInstructorVoiceService.class);
        inbox = mock(InboxMessageRepository.class);
        listener = new RenderBuildEventListener(new ObjectMapper(), builds, voices, inbox,
                Clock.fixed(Instant.parse("2026-11-24T09:00:00Z"), ZoneOffset.UTC), mock(org.springframework.context.ApplicationEventPublisher.class));
    }

    private static Message message(String routingKey, String eventId, String body) {
        MessageProperties properties = new MessageProperties();
        properties.setReceivedRoutingKey(routingKey);
        if (eventId != null) {
            properties.setHeader("eventId", eventId);
        }
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }

    @Test
    void aCompletedResultIsRecordedInTheInboxAndAppliedOnce() throws Exception {
        listener.consume(message("render.lesson.build.completed", "evt-1", COMPLETED));

        ArgumentCaptor<InboxMessage> row = ArgumentCaptor.forClass(InboxMessage.class);
        verify(inbox).saveAndFlush(row.capture());
        assertThat(row.getValue().getEventId()).isEqualTo("evt-1");
        ArgumentCaptor<AiBuildCompletedCommand> command = ArgumentCaptor.forClass(AiBuildCompletedCommand.class);
        verify(builds).markCompleted(command.capture());
        assertThat(command.getValue().buildId()).isEqualTo("b1");
        assertThat(command.getValue().durationSeconds()).isEqualTo(61.5);
        assertThat(command.getValue().files()).extracting(AiBuildCompletedCommand.File::key).containsExactly("k/lesson.mp4");
    }

    @Test
    void aDuplicateEventIdIsANoOp() throws Exception {
        when(inbox.existsById("evt-1")).thenReturn(true);

        listener.consume(message("render.lesson.build.completed", "evt-1", COMPLETED));
        listener.consume(message("render.lesson.build.failed", "evt-1", "{\"buildId\":\"b1\",\"code\":\"RENDER_FAILED\"}"));

        verifyNoInteractions(builds);
        verify(inbox, never()).saveAndFlush(any());
    }

    @Test
    void aFailureIsAppliedWithTheRenderedSeconds() throws Exception {
        listener.consume(message("render.lesson.build.failed", "evt-2",
                "{\"buildId\":\"b1\",\"code\":\"CANCELLED\",\"renderedSeconds\":130}"));

        verify(builds).markFailed("b1", "CANCELLED", null, 130);
    }

    @Test
    void progressNeedsNoInbox() throws Exception {
        listener.consume(message("render.lesson.build.progress", null, "{\"buildId\":\"b1\",\"percent\":40}"));

        verify(builds).markProgress("b1", 40);
        verifyNoInteractions(inbox);
    }

    @Test
    void aResultWithoutAnEventIdGoesToTheDeadLetterQueue() {
        assertThatThrownBy(() -> listener.consume(message("render.lesson.build.completed", null, COMPLETED)))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        verifyNoInteractions(builds);
    }

    @Test
    void aCompletedPreviewIsGivenToTheVoiceAndNotToTheBuilds() throws Exception {
        when(voices.sampleCompleted(any())).thenReturn(true);

        listener.consume(message("render.lesson.build.completed", "evt-3",
                "{\"buildId\":\"sample-1\",\"files\":[{\"role\":\"audio\",\"key\":\"instructors/u1/voice/sample-1-preview.wav\",\"bytes\":9}]}"));

        ArgumentCaptor<AiBuildCompletedCommand> command = ArgumentCaptor.forClass(AiBuildCompletedCommand.class);
        verify(voices).sampleCompleted(command.capture());
        assertThat(command.getValue().buildId()).isEqualTo("sample-1");
        assertThat(command.getValue().files()).extracting(AiBuildCompletedCommand.File::role).containsExactly("audio");
        verify(inbox).saveAndFlush(any());
        verify(builds, never()).markCompleted(any());
    }

    @Test
    void aFailedPreviewIsGivenToTheVoiceAndNotToTheBuilds() throws Exception {
        when(voices.sampleFailed("sample-1", "TTS_FAILED", "no model")).thenReturn(true);

        listener.consume(message("render.lesson.build.failed", "evt-4",
                "{\"buildId\":\"sample-1\",\"code\":\"TTS_FAILED\",\"message\":\"no model\"}"));

        verify(voices).sampleFailed("sample-1", "TTS_FAILED", "no model");
        verify(builds, never()).markFailed(any(), any(), any(), any());
    }

    @Test
    void aDuplicatePreviewResultIsANoOpForTheVoiceToo() throws Exception {
        when(inbox.existsById("evt-5")).thenReturn(true);

        listener.consume(message("render.lesson.build.completed", "evt-5", COMPLETED));

        verifyNoInteractions(voices);
        verifyNoInteractions(builds);
    }
}
