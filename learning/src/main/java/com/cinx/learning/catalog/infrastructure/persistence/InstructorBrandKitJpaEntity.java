package com.cinx.learning.catalog.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity(name = "InstructorBrandKit")
@Table(name = "instructor_brand_kit")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
class InstructorBrandKitJpaEntity {
    @Id @Column(nullable = false) private String userId;
    @Version private Long version;
    private String displayName;
    private String logoLightKey;
    private String logoDarkKey;
    @Column(columnDefinition = "CHAR(7)") private String brandColor;
    @Column(columnDefinition = "CHAR(7)") private String accentColor;
    @Column(nullable = false) private LocalDateTime createdAt;
    @Column(nullable = false) private LocalDateTime updatedAt;
}
