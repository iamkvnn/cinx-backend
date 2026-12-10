package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabGradingMode;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabRecipe;
import com.cinx.learning.lab.domain.LabSignature;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** A lab draft keyed by the lesson's stable id; languages, test cases, hints and a project's files are rewritten with it. */
@Entity(name = "LabLesson")
@Table(name = "lab_lesson")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
class LabLessonJpaEntity {
    @Id
    private String lessonId;

    @Column(nullable = false)
    private String courseId;

    @Version
    @Column(nullable = false)
    private Long version;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LabKind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LabGradingMode gradingMode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LabMode mode;

    @Convert(converter = LabSignatureConverter.class)
    @Column(columnDefinition = "JSON")
    private LabSignature signature;

    @Column(length = 40)
    private String referenceRuntimeId;

    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    private String statement;

    @Column(nullable = false)
    private int estimatedMinutes;

    @Column(nullable = false, precision = 4, scale = 2)
    private BigDecimal passScore;

    private Integer maxSubmissions;

    @Column(nullable = false)
    private int timeLimitMs;

    @Column(nullable = false)
    private int memoryLimitMb;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LabComparator comparator;

    @Column(nullable = false)
    private double floatTolerance;

    @Column(columnDefinition = "MEDIUMTEXT")
    private String sqlSetup;

    private String currentReleaseId;

    @Column(nullable = false)
    @Builder.Default
    private boolean tutorEnabled = true;

    @Column(length = 64)
    private String draftHash;

    @Builder.Default
    @ElementCollection
    @CollectionTable(name = "lab_language", joinColumns = @JoinColumn(name = "lesson_id"))
    @OrderBy("position")
    private List<LabLanguageRow> languages = new ArrayList<>();

    @Builder.Default
    @ElementCollection
    @CollectionTable(name = "lab_test_case", joinColumns = @JoinColumn(name = "lesson_id"))
    @OrderBy("position")
    private List<LabTestCaseRow> testCases = new ArrayList<>();

    @Column(length = 40)
    private String stackId;

    @Builder.Default
    @ElementCollection
    @CollectionTable(name = "lab_project_file", joinColumns = @JoinColumn(name = "lesson_id"))
    @OrderBy("position")
    private List<LabProjectFileRow> files = new ArrayList<>();

    @Column(length = 40)
    private String environmentId;

    @Column(columnDefinition = "MEDIUMTEXT")
    private String setupScript;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private LabMachineProfile machineProfile;

    @Convert(converter = LabRecipeConverter.class)
    @Column(columnDefinition = "JSON")
    private LabRecipe recipe;

    private Integer sessionMinutes;

    @Convert(converter = LabPreviewPortsConverter.class)
    @Column(columnDefinition = "JSON")
    private List<LabPreviewPort> previewPorts;

    @Column(length = 200)
    private String workDir;

    @Builder.Default
    @ElementCollection
    @CollectionTable(name = "lab_step", joinColumns = @JoinColumn(name = "lesson_id"))
    @OrderBy("position")
    private List<LabStepRow> steps = new ArrayList<>();

    @Builder.Default
    @ElementCollection
    @CollectionTable(name = "lab_hint", joinColumns = @JoinColumn(name = "lesson_id"))
    @OrderBy("position")
    private List<LabHintRow> hints = new ArrayList<>();
}
