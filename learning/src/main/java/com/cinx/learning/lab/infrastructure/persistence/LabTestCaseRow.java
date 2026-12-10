package com.cinx.learning.lab.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A lab_test_case row; its id is the domain's, so it survives the rewrite on save. */
@Embeddable
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
class LabTestCaseRow {
    @Column(nullable = false, length = 36)
    private String id;
    @Column(nullable = false)
    private int position;
    @Column(length = 120)
    private String name;
    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    private String input;
    @Column(columnDefinition = "MEDIUMTEXT")
    private String expected;
    @Column(nullable = false)
    private boolean expectedLocked;
    @Column(nullable = false)
    private boolean visible;
    @Column(nullable = false)
    private int weight;
}
