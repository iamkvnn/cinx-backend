package com.cinx.learning.studyplan.application;

import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.lab.application.LabLookup;
import com.cinx.learning.progress.application.ProgressLookup;
import com.cinx.learning.shared.domain.LessonType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NextLessonResolverTest {
    private final LabLookup labs = mock(LabLookup.class);
    private final NextLessonResolver resolver = new NextLessonResolver(mock(CatalogLookup.class), mock(ProgressLookup.class), labs);

    private static LessonInfo lesson(String stableId, LessonType type) {
        return LessonInfo.builder().id("row-" + stableId).stableId(stableId).lessonType(type).sectionId("s1").build();
    }

    @Test
    void aLabLessonLeftToDoTakesTheInstructorsEstimate() {
        when(labs.estimatedMinutes(anyCollection())).thenReturn(Map.of("lab-1", 45));

        var next = resolver.resolve("u1", List.of(lesson("v-1", LessonType.VIDEO), lesson("lab-1", LessonType.LAB)), Set.of("v-1"), "v-1");

        assertThat(next.lesson().getStableId()).isEqualTo("lab-1");
        assertThat(next.remainingMinutes()).isEqualTo(45);
    }

    @Test
    void aLabWithoutAnEstimateKeepsTheDefault() {
        when(labs.estimatedMinutes(anyCollection())).thenReturn(Map.of());

        var next = resolver.resolve("u1", List.of(lesson("lab-1", LessonType.LAB)), Set.of(), null);

        assertThat(next.remainingMinutes()).isEqualTo(StudyPlanScheduler.estimateMinutes(LessonType.LAB, null));
    }
}
