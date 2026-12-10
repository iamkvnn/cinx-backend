package com.cinx.learning.engagement.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cinx.learning.engagement.application.ICampusActivityService;
import com.cinx.learning.engagement.infrastructure.messaging.event.CampusActivityCompleted;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessageRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.dao.DataIntegrityViolationException;

class CampusActivityListenerTest {
    private final InboxMessageRepository inbox = mock(InboxMessageRepository.class);
    private final ICampusActivityService activities = mock(ICampusActivityService.class);
    private final CampusActivityListener listener = new CampusActivityListener(inbox, activities,
            Clock.fixed(Instant.parse("2026-11-02T10:00:00Z"), ZoneOffset.UTC));

    private static CampusActivityCompleted quiz(String eventId, String userId) {
        return new CampusActivityCompleted(eventId, userId, "zone-1", "QUIZ_GAME", 3, 5, null, "2026-11-02T10:00:00Z");
    }

    @Test
    void aNewEventCreditsTheLearnerOnce() {
        when(inbox.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));

        listener.consume(quiz("event-1", "u-1"));

        verify(inbox, times(1)).saveAndFlush(any());
        verify(activities, times(1)).credit("u-1", "QUIZ_GAME", 3, null);
    }

    @Test
    void aDuplicateEventIsASuccessfulNoOp() {
        when(inbox.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate event"));

        listener.consume(quiz("event-1", "u-1"));

        verifyNoInteractions(activities);
    }

    @Test
    void anEventWithoutIdOrUserGoesToTheDeadLetterQueue() {
        assertThatThrownBy(() -> listener.consume(quiz(" ", "u-1"))).isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> listener.consume(quiz("event-2", null))).isInstanceOf(AmqpRejectAndDontRequeueException.class);

        verifyNoInteractions(inbox, activities);
    }
}
