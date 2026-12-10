package com.cinx.learning.catalog.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** The one recorded voice an instructor owns (BR-AIC-24); only its owner may use or hear it (BR-AIC-23). */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InstructorVoice {
    private String userId;
    private String sampleKey;
    /** The sentence the instructor agreed to when saving the recording. */
    private String consentText;
    private InstructorVoiceStatus status;
    /** The VOICE_SAMPLE build behind the preview; it has no AiLessonBuild row. */
    private String sampleBuildId;
    private String previewKey;
    private String error;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
