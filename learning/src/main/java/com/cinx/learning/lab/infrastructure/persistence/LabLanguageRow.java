package com.cinx.learning.lab.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A lab_language row; the lab writes the whole set on every save. */
@Embeddable
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
class LabLanguageRow {
    @Column(nullable = false, length = 40)
    private String runtimeId;
    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    private String starterCode;
    @Column(nullable = false)
    private boolean starterEdited;
    @Column(columnDefinition = "MEDIUMTEXT")
    private String solutionCode;
    @Column(nullable = false)
    private int position;
}
