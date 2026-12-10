package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.BrandTemplateStatus;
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

@Entity(name = "InstructorBrandTemplate")
@Table(name = "instructor_brand_template")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
class InstructorBrandTemplateJpaEntity {
    @Id @Column(nullable = false) private String id;
    @Column(nullable = false) private String userId;
    @Column(nullable = false) private String name;
    @Column(nullable = false) private String sourceKey;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private BrandTemplateStatus status;
    private String failureCode;
    private Double aspect;
    @Column(columnDefinition = "JSON") private String layoutsJson;
    @Column(columnDefinition = "JSON") private String mappingJson;
    @Column(columnDefinition = "JSON") private String themeJson;
    @Column(columnDefinition = "JSON") private String replacedFontsJson;
    @Column(columnDefinition = "JSON") private String warningsJson;
    @Column(nullable = false) private LocalDateTime createdAt;
    @Column(nullable = false) private LocalDateTime updatedAt;
}
