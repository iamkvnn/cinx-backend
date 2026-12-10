package com.cinx.learning.engagement.infrastructure.messaging;

import com.cinx.learning.engagement.application.ICampusActivityService;
import com.cinx.learning.engagement.infrastructure.messaging.event.CampusActivityCompleted;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessage;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessageRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import com.cinx.common.messaging.InboxGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class CampusActivityListener {
    private final InboxMessageRepository inboxRepository;
    private final ICampusActivityService campusActivities;
    private final Clock clock;

    @RabbitListener(queues = "learning.campus-activity.queue", containerFactory = "rabbitListenerContainerFactory")
    @Transactional
    public void consume(CampusActivityCompleted event) {
        if (event.eventId() == null || event.eventId().isBlank() || event.userId() == null || event.userId().isBlank()) {
            // nothing to deduplicate or credit: straight to the dead-letter queue
            throw new AmqpRejectAndDontRequeueException("campus activity without eventId or userId");
        }
        if (!InboxGuard.claim(() -> inboxRepository.saveAndFlush(InboxMessage.builder()
                .eventId(event.eventId())
                .processedAt(LocalDateTime.now(clock))
                .build()))) {
            return;
        }
        campusActivities.credit(event.userId(), event.activity(), event.correct(), event.minutes());
    }
}
