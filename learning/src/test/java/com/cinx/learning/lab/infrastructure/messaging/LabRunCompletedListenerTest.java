package com.cinx.learning.lab.infrastructure.messaging;

import com.cinx.learning.lab.application.ILabAttemptService;
import com.cinx.learning.lab.domain.LabCaseStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabTestStatus;
import com.cinx.learning.lab.infrastructure.messaging.event.LabRunCompletedEvent;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessageRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LabRunCompletedListenerTest {
    private final InboxMessageRepository inbox = mock(InboxMessageRepository.class);
    private final ILabAttemptService attempts = mock(ILabAttemptService.class);
    private final LabRunCompletedListener listener = new LabRunCompletedListener(inbox, attempts, Clock.systemUTC());

    private static LabRunCompletedEvent event(String attemptId) {
        return new LabRunCompletedEvent(attemptId, "OK", null, null,
                List.of(new LabRunCompletedEvent.CaseResult("t1", "OUTPUT_LIMIT", 12, 900, "x", null)),
                Instant.parse("2026-11-15T08:00:00Z"), Instant.parse("2026-11-15T08:00:02Z"));
    }

    @Test
    void aResultIsStoredOnceUnderItsEventId() {
        listener.consume(event("a1"), "evt-1", null);

        ArgumentCaptor<LabRunResult> result = ArgumentCaptor.forClass(LabRunResult.class);
        verify(attempts).complete(eq("a1"), result.capture());
        assertThat(result.getValue().outcome()).isEqualTo(LabRunOutcome.OK);
        assertThat(result.getValue().cases()).singleElement().satisfies(c -> assertThat(c.status()).isEqualTo(LabCaseStatus.OUTPUT_LIMIT));
    }

    @Test
    void aRedeliveredResultIsANoOp() {
        when(inbox.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate eventId"));

        listener.consume(event("a1"), "evt-1", null);

        verifyNoInteractions(attempts);
    }

    @Test
    void aResultWithoutAnIdOrWithAnUnknownStatusGoesToTheDeadLetterQueue() {
        assertThatThrownBy(() -> listener.consume(event("a1"), null, null)).isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> listener.consume(event(" "), "evt-2", null)).isInstanceOf(AmqpRejectAndDontRequeueException.class);
        LabRunCompletedEvent odd = new LabRunCompletedEvent("a1", "MAYBE", null, null, List.of(), Instant.now(), Instant.now());
        assertThatThrownBy(() -> listener.consume(odd, "evt-3", null)).isInstanceOf(AmqpRejectAndDontRequeueException.class);
        verifyNoInteractions(attempts, inbox);
    }

    @Test
    void theMessageIdStandsInForAMissingEventIdHeader() {
        listener.consume(event("a1"), null, "msg-9");

        verify(attempts).complete(eq("a1"), any());
    }

    @Test
    void aProjectResultCarriesItsTestsAndBuildLog() {
        LabRunCompletedEvent project = new LabRunCompletedEvent("a1", "TIME_LIMIT", null, null, List.of(), Instant.parse("2026-11-15T08:00:00Z"),
                Instant.parse("2026-11-15T08:02:00Z"),
                List.of(new LabRunCompletedEvent.TestResult("tests/a.test.js::adds", "tests/a.test.js", "adds", "PASSED", 4, null),
                        new LabRunCompletedEvent.TestResult("tests/a.test.js::subtracts", "tests/a.test.js", "subtracts", "TIME_LIMIT", 100000, "timed out")),
                "last 16 KB");

        LabRunResult result = LabRunCompletedListener.toResult(project);

        assertThat(result.outcome()).isEqualTo(LabRunOutcome.TIME_LIMIT);
        assertThat(result.buildLog()).isEqualTo("last 16 KB");
        assertThat(result.tests()).extracting(LabRunResult.Test::status).containsExactly(LabTestStatus.PASSED, LabTestStatus.TIME_LIMIT);
        assertThat(result.tests().get(1).message()).isEqualTo("timed out");
    }

    @Test
    void aCodePayloadWithoutTestsStillReadsAndMapsToAnEmptyTestList() throws Exception {
        String old = "{\"attemptId\":\"a1\",\"outcome\":\"OK\",\"compileOutput\":null,\"customOutput\":null,\"cases\":["
                + "{\"caseId\":\"t1\",\"status\":\"PASSED\",\"timeMs\":3,\"memoryKb\":10,\"stdout\":\"2\",\"stderr\":null}],"
                + "\"startedAt\":\"2026-11-15T08:00:00Z\",\"finishedAt\":\"2026-11-15T08:00:01Z\"}";
        LabRunCompletedEvent event = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().readValue(old, LabRunCompletedEvent.class);

        LabRunResult result = LabRunCompletedListener.toResult(event);

        assertThat(result.tests()).isEmpty();
        assertThat(result.buildLog()).isNull();
        assertThat(result.cases()).singleElement().satisfies(c -> assertThat(c.status()).isEqualTo(LabCaseStatus.PASSED));
    }
}
