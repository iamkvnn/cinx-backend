package com.cinx.learning.lab.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A lab_hint row. */
@Embeddable
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
class LabHintRow {
    @Column(nullable = false, length = 36)
    private String id;
    @Column(nullable = false)
    private int position;
    @Column(nullable = false, columnDefinition = "TEXT")
    private String body;
}
