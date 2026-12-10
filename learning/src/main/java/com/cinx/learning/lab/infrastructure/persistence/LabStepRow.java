package com.cinx.learning.lab.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;


/** A lab_step row; the lab writes the whole task list on every save. */
@Embeddable
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
class LabStepRow {
    @Column(nullable = false, length = 36)
    private String id;
    @Column(nullable = false)
    private int position;
    @Column(nullable = false, length = 200)
    private String title;
    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    private String body;
    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    private String checkScript;
    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    private String solveScript;
    // JSON text, not a converted List: Hibernate cannot hash a converted collection inside an element collection
    @Column(columnDefinition = "JSON")
    private String hints = "[]";
}
