package com.cinx.learning.catalog.infrastructure.messaging;

import com.cinx.learning.catalog.application.IBrandKitService;
import com.cinx.learning.catalog.application.command.BrandTemplateImportedCommand;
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

class BrandTemplateEventListenerTest {
    private static final String COMPLETED = """
            {"templateId":"t1","aspect":1.778,"layouts":[{"index":0,"name":"Title","texts":[],"shapes":[]}],
             "mapping":{"title":0,"bullets":0,"code":0,"compare":0,"takeaway":0},
             "theme":{"colors":["#112233"],"fonts":["Calibri"]},"replacedFonts":[{"from":"Calibri","to":"noto-sans"}],
             "warnings":["EFFECTS_DROPPED"],"extra":"ignored"}""";
    private static final String FAILED = "{\"templateId\":\"t1\",\"code\":\"MACROS\",\"message\":\"has vbaProject.bin\"}";

    private IBrandKitService brandKits;
    private InboxMessageRepository inbox;
    private BrandTemplateEventListener listener;

    @BeforeEach
    void setUp() {
        brandKits = mock(IBrandKitService.class);
        inbox = mock(InboxMessageRepository.class);
        listener = new BrandTemplateEventListener(new ObjectMapper(), brandKits, inbox,
                Clock.fixed(Instant.parse("2026-11-29T09:00:00Z"), ZoneOffset.UTC));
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
    void aCompletedImportIsRecordedInTheInboxAndAppliedOnce() throws Exception {
        listener.consume(message("render.brand-template.import.completed", "evt-1", COMPLETED));

        ArgumentCaptor<InboxMessage> row = ArgumentCaptor.forClass(InboxMessage.class);
        verify(inbox).saveAndFlush(row.capture());
        assertThat(row.getValue().getEventId()).isEqualTo("evt-1");
        ArgumentCaptor<BrandTemplateImportedCommand> command = ArgumentCaptor.forClass(BrandTemplateImportedCommand.class);
        verify(brandKits).templateImported(command.capture());
        assertThat(command.getValue().templateId()).isEqualTo("t1");
        assertThat(command.getValue().aspect()).isEqualTo(1.778);
        assertThat(command.getValue().layouts().size()).isEqualTo(1);
        assertThat(command.getValue().warnings().get(0).asText()).isEqualTo("EFFECTS_DROPPED");
        assertThat(command.getValue().replacedFonts().get(0).path("to").asText()).isEqualTo("noto-sans");
    }

    @Test
    void aFailedImportCarriesItsCode() throws Exception {
        listener.consume(message("render.brand-template.import.failed", "evt-2", FAILED));

        verify(brandKits).templateImportFailed("t1", "MACROS");
    }

    @Test
    void aDuplicateEventIdIsANoOp() throws Exception {
        when(inbox.existsById("evt-1")).thenReturn(true);

        listener.consume(message("render.brand-template.import.completed", "evt-1", COMPLETED));
        listener.consume(message("render.brand-template.import.failed", "evt-1", FAILED));

        verifyNoInteractions(brandKits);
        verify(inbox, never()).saveAndFlush(any());
    }

    @Test
    void aResultWithoutAnEventIdOrTemplateIdGoesToTheDeadLetterQueue() {
        assertThatThrownBy(() -> listener.consume(message("render.brand-template.import.completed", null, COMPLETED)))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> listener.consume(message("render.brand-template.import.failed", "evt-3", "{\"code\":\"MACROS\"}")))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        verifyNoInteractions(brandKits);
    }

    @Test
    void anUnknownRoutingKeyIsIgnored() throws Exception {
        listener.consume(message("render.something.else", "evt-4", "{}"));

        verifyNoInteractions(brandKits, inbox);
    }
}
