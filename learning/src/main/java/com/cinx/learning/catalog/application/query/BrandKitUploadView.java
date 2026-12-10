package com.cinx.learning.catalog.application.query;

/** A short-lived private PUT URL and the key to confirm the upload with. */
public record BrandKitUploadView(String uploadUrl, String fileKey) {
}
