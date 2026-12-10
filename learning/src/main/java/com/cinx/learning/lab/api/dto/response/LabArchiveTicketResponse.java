package com.cinx.learning.lab.api.dto.response;

import java.time.Instant;

/** The work dir as .tar.gz through the gateway: a one-time ticket, 60 s */
public record LabArchiveTicketResponse(String archiveUrl, Instant expiresAt) {
}
