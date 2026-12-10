package com.cinx.learning.lab.application;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Settings of the machine sessions: the secret learning and the runner share to sign tickets, where the browser reaches the
 * socket (the gateway) and the preview (the runner's own origin), and the system-wide cap on live machines.
 */
@Component
public record LabSessionProperties(
        @Value("${cinx.lab.session.ticket-secret}") String ticketSecret,
        @Value("${cinx.lab.session.socket-base-url}") String socketBaseUrl,
        @Value("${cinx.lab.session.preview-base-url}") String previewBaseUrl,
        @Value("${cinx.lab.session.max-sessions:3}") int maxSessions) {
}
