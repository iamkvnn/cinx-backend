package com.cinx.learning.lab.infrastructure.messaging;

import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.shared.infrastructure.messaging.OutboxEventPublisher;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class LabRunPublisherTest {
    @Test
    void aRunGoesThroughTheOutboxOnTheContractedRoute() {
        OutboxEventPublisher outbox = mock(OutboxEventPublisher.class);
        LabRunRequested run = new LabRunRequested("attempt-1", "lesson-1", "release-1", "hash", "SUBMIT", "java-21", "class Solution {}",
                null, List.of("t1"), new LabRunRequested.Limits(4000, 256, 65536));

        new LabRunPublisher(outbox).request(run);

        verify(outbox).enqueue(anyString(), eq("LabAttempt"), eq("attempt-1"), eq("LabRunRequested"), eq(1),
                eq("learning.events.exchange"), eq("learning.lab.run.requested"), eq(run), eq(Map.of()));
    }

    @Test
    void aProjectRunHasItsOwnRoutingKeyAndAPayloadWithKindAndFiles() throws Exception {
        OutboxEventPublisher outbox = mock(OutboxEventPublisher.class);
        LabRunRequested run = new LabRunRequested("attempt-2", "lesson-1", "release-1", "hash", "RUN", "node-api", "",
                null, List.of(), new LabRunRequested.Limits(120000, 1024, 65536), "PROJECT", Map.of("src/a.js", "x"));

        new LabRunPublisher(outbox).request(run);

        verify(outbox).enqueue(anyString(), eq("LabAttempt"), eq("attempt-2"), eq("LabRunRequested"), eq(1),
                eq("learning.events.exchange"), eq("learning.lab.project-run.requested"), eq(run), eq(Map.of()));
        String wire = new ObjectMapper().writeValueAsString(run);
        assertThat(wire).contains("\"kind\":\"PROJECT\"").contains("\"files\":{\"src/a.js\":\"x\"}").doesNotContain("project\":");
    }

    @Test
    void aCodePayloadStaysAsItWasWithoutKindOrFiles() throws Exception {
        LabRunRequested run = new LabRunRequested("attempt-1", "lesson-1", "release-1", "hash", "SUBMIT", "java-21", "class Solution {}",
                null, List.of("t1"), new LabRunRequested.Limits(4000, 256, 65536));

        String wire = new ObjectMapper().writeValueAsString(run);

        assertThat(wire).doesNotContain("kind").doesNotContain("files").contains("\"source\":\"class Solution {}\"");
        assertThat(run.isProject()).isFalse();
    }
}
