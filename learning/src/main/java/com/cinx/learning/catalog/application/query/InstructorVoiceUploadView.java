package com.cinx.learning.catalog.application.query;

/** A short-lived PUT URL for the recording and the key to confirm it with. */
public record InstructorVoiceUploadView(String uploadUrl, String fileKey) {
}
