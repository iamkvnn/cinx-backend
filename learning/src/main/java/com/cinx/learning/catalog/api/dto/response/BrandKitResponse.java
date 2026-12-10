package com.cinx.learning.catalog.api.dto.response;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** assets maps every image key of the kit and its templates to a signed GET URL that expires in 15 minutes. */
public record BrandKitResponse(String displayName, String logoLightKey, String logoDarkKey, String brandColor, String accentColor,
                               long version, LocalDateTime updatedAt, List<BrandTemplateResponse> templates,
                               Map<String, String> assets) {
}
