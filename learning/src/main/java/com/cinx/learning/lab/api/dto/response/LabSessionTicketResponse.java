package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

/** The socket URL with its one-time ticket (60 s) and the preview URL on the runner's own origin (the web's {@code LabSessionTicket}). */
public record LabSessionTicketResponse(String socketUrl, List<Preview> previews, String previewUrl, Instant expiresAt) {
    @Schema(name = "LabSessionTicketPreview")
    public record Preview(int port, String label, String url) {
    }
}
