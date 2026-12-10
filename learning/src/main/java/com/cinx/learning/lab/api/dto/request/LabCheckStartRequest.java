package com.cinx.learning.lab.api.dto.request;

/** Starts the check of the saved draft whose hash the Studio holds. */
public record LabCheckStartRequest(String contentHash) {
}
