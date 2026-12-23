package com.cinx.learning.catalog.infrastructure.messaging;

import com.cinx.learning.catalog.application.IAiLessonBuildService;
import com.cinx.learning.catalog.application.IInstructorVoiceService;
import com.cinx.learning.catalog.application.command.AiBuildCompletedCommand;
import com.cinx.learning.catalog.infrastructure.messaging.event.LessonBuildCompletedEvent;
import com.cinx.learning.catalog.infrastructure.messaging.event.LessonBuildFailedEvent;
import com.cinx.learning.catalog.infrastructure.messaging.event.LessonBuildProgressEvent;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessage;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessageRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.cinx.learning.catalog.application.AiBuildRenderedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDateTime;

/**
 * render.lesson.build.progress, .completed and .failed (v1). A result's inbox row and everything it changes (the build,
 * its minutes, the notification, or an instructor's voice preview) commit together, and a duplicate eventId is a no-op. Progress changes no money and
 * only ever raises the percent, so it needs no inbox row.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class RenderBuildEventListener {
    static final String QUEUE = "learning.render-build.queue";

    private final ObjectMapper objectMapper;
    private final IAiLessonBuildService buildService;
    private final IInstructorVoiceService voiceService;
    private final InboxMessageRepository inboxRepository;
    private final Clock clock;
    private final ApplicationEventPublisher publisher;

    @RabbitListener(queues = QUEUE)
    @Transactional(rollbackFor = IOException.class)
    public void consume(Message message) throws IOException {
        String routingKey = message.getMessageProperties().getReceivedRoutingKey();
        byte[] body = message.getBody();
        switch (routingKey == null ? "" : routingKey) {
            case "render.lesson.build.progress" -> {
                LessonBuildProgressEvent event = objectMapper.readValue(body, LessonBuildProgressEvent.class);
                if (event.buildId() != null) {
                    buildService.markProgress(event.buildId(), event.percent());
                }
            }
            case "render.lesson.build.completed" -> {
                LessonBuildCompletedEvent event = objectMapper.readValue(body, LessonBuildCompletedEvent.class);
                if (firstSeen(message, event.buildId())) {
                    AiBuildCompletedCommand result = new AiBuildCompletedCommand(event.buildId(),
                            event.files() == null ? null : event.files().stream()
                                    .map(file -> new AiBuildCompletedCommand.File(file.role(), file.key(), file.bytes())).toList(),
                            event.durationSeconds(), event.rendererVersion());
                    // a voice preview has no build row: it belongs to the instructor_voice that named it
                    if (!voiceService.sampleCompleted(result)) {
                        buildService.markCompleted(result);
                        publisher.publishEvent(new AiBuildRenderedEvent(result.buildId()));
                    }
                }
            }
            case "render.lesson.build.failed" -> {
                LessonBuildFailedEvent event = objectMapper.readValue(body, LessonBuildFailedEvent.class);
                if (firstSeen(message, event.buildId())) {
                    if (!voiceService.sampleFailed(event.buildId(), event.code(), event.message())) {
                        buildService.markFailed(event.buildId(), event.code(), event.message(), event.renderedSeconds());
                    }
                }
            }
            default -> log.warn("Ignored unsupported render routing key: {}", routingKey);
        }
    }

    /** False for an event already applied; a result with no eventId or buildId has nothing to deduplicate and goes to the DLQ. */
    private boolean firstSeen(Message message, String buildId) {
        Object header = message.getMessageProperties().getHeader("eventId");
        String id = header != null && !header.toString().isBlank() ? header.toString() : message.getMessageProperties().getMessageId();
        if (id == null || id.isBlank() || buildId == null || buildId.isBlank()) {
            throw new AmqpRejectAndDontRequeueException("render result without eventId or buildId");
        }
        if (inboxRepository.existsById(id)) {
            return false;
        }
        // two deliveries racing here fail on the key, roll back and retry into the check above
        inboxRepository.saveAndFlush(InboxMessage.builder().eventId(id).processedAt(LocalDateTime.now(clock)).build());
        return true;
    }
}
