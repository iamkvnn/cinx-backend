package com.cinx.learning.lab.application.query;

import java.time.Instant;

/** "Tải thư mục về": the runner's address of the work dir archive, with a one-time ticket that expires at {@code expiresAt} */
public record LabArchiveTicketView(String archiveUrl, Instant expiresAt) {
}
