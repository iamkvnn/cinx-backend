package com.cinx.learning.lab.api.kind;

import com.cinx.learning.lab.domain.LabKind;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LabKindPackagesTest {
    @Test
    void everyKindHasAPackageAndAKindlessOneIsCode() {
        for (LabKind kind : LabKind.values()) {
            assertThat(LabKindPackages.of(kind).kind()).isEqualTo(kind);
            assertThat(LabKindPackages.of(kind).fields()).isNotEmpty();
        }
        assertThat(LabKindPackages.of(null).kind()).isEqualTo(LabKind.CODE);
    }
}
