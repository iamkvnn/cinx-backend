package com.cinx.learning.lab.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * A learner's saved work for one lesson and runtime. A PROJECT's row uses the stack id as {@code runtimeId}, an empty
 * {@code source}, and keeps its files (path to content).
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabWorkspace {
    private String userId;
    private String lessonId;
    private String runtimeId;
    private String source;
    private LocalDateTime updatedAt;
    /** PROJECT only; null for CODE */
    private Map<String, String> files;
}
