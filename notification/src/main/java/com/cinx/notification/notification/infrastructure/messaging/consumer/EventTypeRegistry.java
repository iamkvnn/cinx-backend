package com.cinx.notification.notification.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;

import java.util.HashMap;
import java.util.Map;

/**
 * Event type name to the handler of that event's payload. A listener registers each type once, so a new event type
 * is one more entry rather than one more switch branch.
 */
final class EventTypeRegistry {

    @FunctionalInterface
    interface Handler<E> {
        void handle(E event, Channel channel, long tag, String messageId);
    }

    @FunctionalInterface
    private interface Route {
        void route(ObjectMapper mapper, Map<String, Object> payload, Channel channel, long tag, String messageId);
    }

    private final Map<String, Route> routes = new HashMap<>();

    <E> EventTypeRegistry on(Class<E> type, Handler<E> handler, String... eventTypes) {
        Route route = (mapper, payload, channel, tag, messageId) ->
                handler.handle(mapper.convertValue(payload, type), channel, tag, messageId);
        for (String eventType : eventTypes) {
            routes.put(eventType, route);
        }
        return this;
    }

    /** Converts the payload to the registered event class and hands it over; false when the type is unknown. */
    boolean dispatch(String eventType, ObjectMapper mapper, Map<String, Object> payload, Channel channel, long tag,
                     String messageId) {
        Route route = routes.get(eventType);
        if (route == null) return false;
        route.route(mapper, payload, channel, tag, messageId);
        return true;
    }
}
