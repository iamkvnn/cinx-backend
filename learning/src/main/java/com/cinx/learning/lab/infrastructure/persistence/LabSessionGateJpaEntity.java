package com.cinx.learning.lab.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** The single lab_session_gate row. */
@Entity(name = "LabSessionGate")
@Table(name = "lab_session_gate")
@Getter
@NoArgsConstructor
class LabSessionGateJpaEntity {
    @Id
    @Column(nullable = false)
    private Byte id;
}
