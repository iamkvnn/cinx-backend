package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.InstructorVoiceStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity(name = "InstructorVoice")
@Table(name = "instructor_voice")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
class InstructorVoiceJpaEntity {
    @Id @Column(nullable = false) private String userId;
    @Column(nullable = false) private String sampleKey;
    @Column(nullable = false) private String consentText;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private InstructorVoiceStatus status;
    @Column(nullable = false) private String sampleBuildId;
    private String previewKey;
    private String error;
    @Column(nullable = false) private LocalDateTime createdAt;
    @Column(nullable = false) private LocalDateTime updatedAt;
}
