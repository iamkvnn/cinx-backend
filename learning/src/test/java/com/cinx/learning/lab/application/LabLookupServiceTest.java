package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabLesson;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LabLookupServiceTest {
    private final LabFakes.Labs labs = new LabFakes.Labs();
    private final LabLookupService lookup = new LabLookupService(labs);

    @Test
    void onlyAPublishedLabCountsAsReleasedAndEachLabHasItsOwnEstimate() {
        labs.save(LabLesson.builder().lessonId("l1").courseId("c1").currentReleaseId("r1").estimatedMinutes(45).build());
        labs.save(LabLesson.builder().lessonId("l2").courseId("c1").build());

        assertThat(lookup.released(List.of("l1", "l2", "no-lab"))).containsExactly("l1");
        assertThat(lookup.estimatedMinutes(List.of("l1", "l2", "no-lab"))).containsOnly(
                org.assertj.core.api.Assertions.entry("l1", 45), org.assertj.core.api.Assertions.entry("l2", 20));
    }
}
