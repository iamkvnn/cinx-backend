package com.cinx.learning.catalog.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** An instructor's brand: the one kit per user that the styles of their courses start from (BR-AIS-01). */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InstructorBrandKit {
    private String userId;
    /** Lock version; null until the first save. */
    private Long version;
    private String displayName;
    /** Object keys of PNG or JPEG logos under the owner's brand prefix. */
    private String logoLightKey;
    private String logoDarkKey;
    private String brandColor;
    private String accentColor;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
