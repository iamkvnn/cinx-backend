package com.cinx.learning.lab.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Map;

@Entity(name = "LabWorkspace")
@Table(name = "lab_workspace")
@IdClass(LabWorkspaceJpaEntity.Key.class)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
class LabWorkspaceJpaEntity {
    @Id
    @Column(nullable = false)
    private String userId;

    @Id
    @Column(nullable = false)
    private String lessonId;

    @Id
    @Column(nullable = false, length = 40)
    private String runtimeId;

    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    private String source;

    @Column(nullable = false)
    private LocalDateTime updatedAt;

    @Convert(converter = LabFilesConverter.class)
    @Column(columnDefinition = "JSON")
    private Map<String, String> files;

    public record Key(String userId, String lessonId, String runtimeId) implements Serializable {
    }
}
