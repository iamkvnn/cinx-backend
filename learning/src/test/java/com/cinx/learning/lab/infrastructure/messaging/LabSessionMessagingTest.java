package com.cinx.learning.lab.infrastructure.messaging;

import com.cinx.learning.lab.application.ILabSessionService;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.event.LabSessionRequested;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabSession;
import com.cinx.learning.lab.infrastructure.messaging.event.LabRunCompletedEvent;
import com.cinx.learning.lab.infrastructure.messaging.event.LabSessionUpdatedEvent;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessageRepository;
import com.cinx.learning.shared.infrastructure.messaging.OutboxEventPublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LabSessionMessagingTest {
    private static final Instant AT = Instant.parse("2026-11-15T08:00:00Z");
    private final ObjectMapper wire = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final InboxMessageRepository inbox = mock(InboxMessageRepository.class);
    private final ILabSessionService sessions = mock(ILabSessionService.class);
    private final LabSessionUpdatedListener listener = new LabSessionUpdatedListener(inbox, sessions, Clock.systemUTC());

    @Test
    void aStartGoesThroughTheOutboxOnTheContractedRouteAndAStopCarriesOnlyItsId() throws Exception {
        OutboxEventPublisher outbox = mock(OutboxEventPublisher.class);
        LabSessionRequested start = LabSessionRequested.start("s1", "lesson-1", "release-1", "hash", "LEARN", 60, 15, AT);
        LabSessionRequested stop = LabSessionRequested.stop("s1", AT);

        new LabSessionPublisher(outbox).request(start);
        new LabSessionPublisher(outbox).request(stop);

        verify(outbox).enqueue(anyString(), eq("LabSession"), eq("s1"), eq("LabSessionRequested"), eq(1),
                eq("learning.events.exchange"), eq("learning.lab.session.requested"), eq(start), eq(Map.of()));
        verify(outbox).enqueue(anyString(), eq("LabSession"), eq("s1"), eq("LabSessionRequested"), eq(1),
                eq("learning.events.exchange"), eq("learning.lab.session.requested"), eq(stop), eq(Map.of()));
        assertThat(wire.writeValueAsString(stop)).isEqualTo("{\"sessionId\":\"s1\",\"action\":\"STOP\",\"requestedAt\":\"2026-11-15T08:00:00Z\"}");
        assertThat(wire.writeValueAsString(start)).contains("\"action\":\"START\"", "\"minutes\":60", "\"idleMinutes\":15", "\"purpose\":\"LEARN\"",
                "\"releaseId\":\"release-1\"", "\"contentHash\":\"hash\"", "\"lessonId\":\"lesson-1\"");
    }

    @Test
    void anEnvironmentRunHasItsOwnRoutingKeyAndTheSessionIdInThePayload() throws Exception {
        OutboxEventPublisher outbox = mock(OutboxEventPublisher.class);
        LabRunRequested run = new LabRunRequested("a1", "lesson-1", "release-1", "hash", "SUBMIT", "ubuntu-base", "", null, List.of(),
                new LabRunRequested.Limits(90000, 1024, 65536), "ENVIRONMENT", null, "s1");

        new LabRunPublisher(outbox).request(run);

        verify(outbox).enqueue(anyString(), eq("LabAttempt"), eq("a1"), eq("LabRunRequested"), eq(1),
                eq("learning.events.exchange"), eq("learning.lab.session-run.requested"), eq(run), eq(Map.of()));
        assertThat(wire.writeValueAsString(run)).contains("\"kind\":\"ENVIRONMENT\"", "\"sessionId\":\"s1\"").doesNotContain("files");
        LabRunRequested check = new LabRunRequested("a2", "lesson-1", "release-1", "hash", "VALIDATE_ENVIRONMENT", "ubuntu-base", "", null, List.of(),
                new LabRunRequested.Limits(90000, 1024, 65536), "ENVIRONMENT", null);
        assertThat(wire.writeValueAsString(check)).doesNotContain("sessionId");
    }

    @Test
    void anUpdateReachesTheSessionsOnceUnderItsEventId() {
        listener.consume(new LabSessionUpdatedEvent("s1", "READY", null, null, null, AT, AT.plusSeconds(3600), AT), "evt-1", null);

        verify(sessions).onUpdated("s1", LabSession.Status.READY, null, null, null, AT, AT.plusSeconds(3600));
    }

    @Test
    void anEndedUpdateCarriesItsReasonAndAFailedOneItsDetail() {
        listener.consume(new LabSessionUpdatedEvent("s1", "ENDED", null, "IDLE", null, null, null, AT), "evt-1", null);
        listener.consume(new LabSessionUpdatedEvent("s2", "STARTING", "SETUP", null, null, null, null, AT), "evt-2", null);
        listener.consume(new LabSessionUpdatedEvent("s3", "FAILED", null, "FAILED", "setup exited 2", null, null, AT), "evt-3", null);

        verify(sessions).onUpdated("s1", LabSession.Status.ENDED, null, LabSession.EndReason.IDLE, null, null, null);
        verify(sessions).onUpdated("s2", LabSession.Status.STARTING, LabSession.Stage.SETUP, null, null, null, null);
        verify(sessions).onUpdated("s3", LabSession.Status.FAILED, null, LabSession.EndReason.FAILED, "setup exited 2", null, null);
    }

    @Test
    void aRedeliveredUpdateIsANoOp() {
        when(inbox.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate eventId"));

        listener.consume(new LabSessionUpdatedEvent("s1", "READY", null, null, null, AT, null, AT), "evt-1", null);

        verifyNoInteractions(sessions);
    }

    @Test
    void anUpdateWithoutAnIdOrWithAnUnknownStatusGoesToTheDeadLetterQueue() {
        assertThatThrownBy(() -> listener.consume(new LabSessionUpdatedEvent("s1", "READY", null, null, null, AT, null, AT), null, null))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> listener.consume(new LabSessionUpdatedEvent("", "READY", null, null, null, AT, null, AT), "e", null))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> listener.consume(new LabSessionUpdatedEvent("s1", "EXPLODED", null, null, null, AT, null, AT), "e", null))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> listener.consume(new LabSessionUpdatedEvent("s1", "ENDED", null, "BORED", null, AT, null, AT), "e", null))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        verifyNoInteractions(sessions);
    }

    @Test
    void aRunResultCarriesStepsAndTheEnvironmentCheckIntoTheDomainResult() {
        LabRunCompletedEvent event = new LabRunCompletedEvent("a1", "OK", null, null, List.of(), AT, AT.plusSeconds(4), null, null,
                List.of(new LabRunCompletedEvent.StepResult("install", true, "ok", 120)),
                new LabRunCompletedEvent.EnvironmentCheck(true, "log", 900, List.of(
                        new LabRunCompletedEvent.CheckStep("install", false, "no", true, null, true, "yes"))));

        LabRunResult result = LabRunCompletedListener.toResult(event);

        assertThat(result.outcome()).isEqualTo(LabRunOutcome.OK);
        assertThat(result.steps()).containsExactly(new LabRunResult.Step("install", true, "ok", 120));
        assertThat(result.environmentCheck()).isEqualTo(new LabCheck.Environment(true, "log", 900,
                List.of(new LabCheck.EnvironmentStep("install", false, "no", true, null, true, "yes"))));
        assertThat(LabRunCompletedListener.toResult(new LabRunCompletedEvent("a2", "SESSION_GONE", null, null, null, AT, AT)).outcome())
                .isEqualTo(LabRunOutcome.SESSION_GONE);
        assertThat(LabRunCompletedListener.toResult(new LabRunCompletedEvent("a2", "OK", null, null, null, AT, AT)).steps()).isEmpty();
    }

    @Test
    void theResultSurvivesTheJsonItIsStoredAs() throws Exception {
        ObjectMapper stored = new ObjectMapper().registerModule(new JavaTimeModule());
        LabRunResult result = new LabRunResult(LabRunOutcome.OK, null, null, List.of(), AT, AT, List.of(), null,
                List.of(new LabRunResult.Step("a", false, "m", 3)),
                new LabCheck.Environment(true, null, 1, List.of(new LabCheck.EnvironmentStep("a", false, null, true, null, true, null))));

        LabRunResult back = stored.readValue(stored.writeValueAsString(result), LabRunResult.class);

        assertThat(back).isEqualTo(result);
    }
}
