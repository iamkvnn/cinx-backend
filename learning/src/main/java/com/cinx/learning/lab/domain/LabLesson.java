package com.cinx.learning.lab.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * The draft of a LAB lesson, keyed by the lesson's stable id; it owns its languages, test cases and hints.
 * Learners never read it: they get the current release.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabLesson {
    private String lessonId;
    /** The course the lesson belongs to, set when the lab is created */
    private String courseId;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    @Builder.Default
    private LabKind kind = LabKind.CODE;
    @Builder.Default
    private LabGradingMode gradingMode = LabGradingMode.IO;
    @Builder.Default
    private LabMode mode = LabMode.FUNCTION;
    /** Null in PROGRAM mode */
    private LabSignature signature;
    /** The runtime whose solution fills the expected outputs */
    private String referenceRuntimeId;
    @Builder.Default
    private String statement = "";
    @Builder.Default
    private int estimatedMinutes = 20;
    @Builder.Default
    private BigDecimal passScore = new BigDecimal("5.00");
    /** Null: unlimited */
    private Integer maxSubmissions;
    @Builder.Default
    private int timeLimitMs = 2000;
    @Builder.Default
    private int memoryLimitMb = 256;
    @Builder.Default
    private LabComparator comparator = LabComparator.VALUE;
    @Builder.Default
    private double floatTolerance = 1e-6;
    /** PostgreSQL runtime only: run before the learner's query */
    private String sqlSetup;
    private String currentReleaseId;
    /** Whether learners may ask CozX in this lab; read live from the lesson, not frozen in a release */
    @Builder.Default
    private boolean tutorEnabled = true;
    /** Hash of the content a release would snapshot; a check and a release match on it */
    private String draftHash;
    @Builder.Default
    private List<LabLanguage> languages = new ArrayList<>();
    @Builder.Default
    private List<LabTestCase> testCases = new ArrayList<>();
    @Builder.Default
    private List<LabHint> hints = new ArrayList<>();
    /** PROJECT only: an id of the stack catalog; null for CODE */
    private String stackId;
    /** PROJECT only: the project tree */
    @Builder.Default
    private List<LabProjectFile> files = new ArrayList<>();
    /** ENVIRONMENT only: an id of the environment catalog; null for the other kinds */
    private String environmentId;
    /** ENVIRONMENT only: runs as root once before the learner enters; blank unless the profile is ROOT */
    private String setupScript;
    /** ENVIRONMENT only: STANDARD prepares the machine from the recipe, ROOT from the setup script too */
    @Builder.Default
    private LabMachineProfile machineProfile = LabMachineProfile.STANDARD;
    /** ENVIRONMENT only: the machine's preparation from the catalog's allow-lists */
    @Builder.Default
    private LabRecipe recipe = LabRecipe.EMPTY;
    /** ENVIRONMENT only: the length of one session */
    private Integer sessionMinutes;
    /** ENVIRONMENT only: the ports the learner opens as preview tabs, in order; empty when there is no preview */
    @Builder.Default
    private List<LabPreviewPort> previewPorts = new ArrayList<>();
    /** ENVIRONMENT only: where the file editor's tree starts */
    private String workDir;
    /** ENVIRONMENT only: the tasks, in order */
    @Builder.Default
    private List<LabStep> steps = new ArrayList<>();
}
