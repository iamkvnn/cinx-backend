package com.cinx.learning.catalog.api.dto.request;

import jakarta.validation.constraints.Size;

/** Every field is optional; the service checks the keys, the colours and the stored logo files. */
public record SaveBrandKitRequest(@Size(max = 60) String displayName, @Size(max = 300) String logoLightKey,
                                  @Size(max = 300) String logoDarkKey, @Size(max = 7) String brandColor,
                                  @Size(max = 7) String accentColor) {
}
