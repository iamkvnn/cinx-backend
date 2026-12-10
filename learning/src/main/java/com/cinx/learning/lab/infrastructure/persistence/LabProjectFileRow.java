package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabFileRole;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A lab_project_file row; the lab writes the whole tree on every save. */
@Embeddable
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
class LabProjectFileRow {
    @Column(nullable = false, length = 36)
    private String id;
    @Column(nullable = false, length = 400)
    private String path;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LabFileRole role;
    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    private String solutionContent;
    @Column(columnDefinition = "MEDIUMTEXT")
    private String starterContent;
    @Column(nullable = false)
    private boolean starterEdited;
    @Column(nullable = false)
    private int position;
}
