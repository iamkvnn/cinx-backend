package com.cinx.notification.dispatch.infrastructure.channel;

import com.cinx.notification.dispatch.application.NotificationDispatchService;
import com.cinx.notification.notification.infrastructure.messaging.context.NotificationContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationChannelPayloadTest {

    @Test
    void eachChannelReceivesItsOwnPartOfTheContext() {
        RecordingStrategy email = new RecordingStrategy("EMAIL", ctx -> ctx.emailPayload());
        RecordingStrategy push = new RecordingStrategy("PUSH", ctx -> ctx.pushPayload());
        NotificationDispatchService service = new NotificationDispatchService(
                new NotificationFactory(List.of(email, push)));

        service.dispatch(NotificationContext.builder().channels(List.of("EMAIL", "PUSH"))
                .emailPayload(Map.of("to", "a")).pushPayload(Map.of("title", "t")).build());

        assertThat(email.sent).containsExactly(Map.of("to", "a"));
        assertThat(push.sent).containsExactly(Map.of("title", "t"));
    }

    @Test
    void aChannelWithoutAPayloadFailsTheDispatch() {
        RecordingStrategy push = new RecordingStrategy("PUSH", ctx -> ctx.pushPayload());
        NotificationDispatchService service = new NotificationDispatchService(new NotificationFactory(List.of(push)));

        assertThatThrownBy(() -> service.dispatch(NotificationContext.builder().channels(List.of("PUSH")).build()))
                .hasMessageContaining("1 channel");
        assertThat(push.sent).isEmpty();
    }

    private static class RecordingStrategy implements NotificationChannelStrategy {
        final String name;
        final java.util.function.Function<NotificationContext, Map<String, Object>> pick;
        final java.util.List<Map<String, Object>> sent = new java.util.ArrayList<>();

        RecordingStrategy(String name, java.util.function.Function<NotificationContext, Map<String, Object>> pick) {
            this.name = name;
            this.pick = pick;
        }

        @Override public void send(Map<String, Object> payload) { sent.add(payload); }
        @Override public Map<String, Object> payloadOf(NotificationContext context) { return pick.apply(context); }
        @Override public String getChannelName() { return name; }
    }
}
