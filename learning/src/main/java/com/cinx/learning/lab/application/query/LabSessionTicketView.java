package com.cinx.learning.lab.application.query;

import java.time.Instant;
import java.util.List;

/** The socket's URL with its one-time ticket, and the preview's URL with its own ticket (null when the lab has no preview port). */
public record LabSessionTicketView(String socketUrl, List<Preview> previews, String previewUrl, Instant expiresAt) {
    /** One preview tab: the machine's port, its label and its own ticketed address */
    public record Preview(int port, String label, String url) {
    }
}
