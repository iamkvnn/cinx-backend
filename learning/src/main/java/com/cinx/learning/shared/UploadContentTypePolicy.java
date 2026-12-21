package com.cinx.learning.shared;

import java.util.Set;

/** Content types allowed for public course files and learner assignment attachments. */
public final class UploadContentTypePolicy {
    public static final Set<String> PUBLIC_ATTACHMENT_TYPES = Set.of(
            "image/png", "image/jpeg", "image/webp", "image/gif",
            "video/mp4", "video/webm", "video/quicktime",
            "application/pdf", "application/zip", "text/plain", "text/csv",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private UploadContentTypePolicy() {
    }
}
