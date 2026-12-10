package com.cinx.learning.lab.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * One task of an ENVIRONMENT lab. {@code checkScript} exits 0 when the task is done and its stdout is the learner's message;
 * {@code solveScript} brings a fresh machine to that state. Neither is ever sent to a learner before the solution opens.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabStep {
    private String id;
    private int position;
    private String title;
    private String body;
    private String checkScript;
    private String solveScript;
    @Builder.Default
    private List<String> hints = new ArrayList<>();
}
