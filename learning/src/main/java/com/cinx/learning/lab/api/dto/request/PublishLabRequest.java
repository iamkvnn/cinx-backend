package com.cinx.learning.lab.api.dto.request;

/** The content the author saw pass its check; publishing fails when the draft has changed since. */
public record PublishLabRequest(String contentHash) {
}
