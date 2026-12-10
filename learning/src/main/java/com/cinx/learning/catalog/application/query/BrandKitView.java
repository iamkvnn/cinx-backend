package com.cinx.learning.catalog.application.query;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** The instructor's kit, colours already adjusted for contrast; {@code assets} maps every image key to a short-lived GET URL. */
public record BrandKitView(String displayName, String logoLightKey, String logoDarkKey, String brandColor, String accentColor,
                           long version, LocalDateTime updatedAt, List<BrandTemplateView> templates, Map<String, String> assets) {
}
