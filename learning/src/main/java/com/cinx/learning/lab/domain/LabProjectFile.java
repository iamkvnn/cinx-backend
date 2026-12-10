package com.cinx.learning.lab.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * One file of a PROJECT lab's draft. {@code solutionContent} is the file itself unless it is EDITABLE, where it is the
 * reference solution and {@code starterContent} what the learner starts from.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabProjectFile {
    private String id;
    private String path;
    private LabFileRole role;
    private String solutionContent;
    /** EDITABLE only; derived from the solution's markers unless {@code starterEdited} */
    private String starterContent;
    private boolean starterEdited;
    private int position;
}
