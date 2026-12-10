package com.cinx.learning.lab.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A runtime a lab offers, with the learner's starter and the author's solution in it. */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabLanguage {
    private String runtimeId;
    /** Generated on save from the signature or the solution, unless the author edited it */
    private String starterCode;
    private boolean starterEdited;
    private String solutionCode;
    private int position;
}
