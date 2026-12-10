package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabHint;
import com.cinx.learning.lab.domain.LabLanguage;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabSignature;
import com.cinx.learning.lab.domain.LabTestCase;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LabLessonPersistenceMapperTest {
    private final LabLessonPersistenceMapper mapper = Mappers.getMapper(LabLessonPersistenceMapper.class);
    private final LabSignatureConverter converter = new LabSignatureConverter();

    private static LabSignature signature() {
        return new LabSignature("merge", List.of(new LabSignature.Param("slots", "int[][]")), "int[][]");
    }

    private static LabLesson lab() {
        return LabLesson.builder()
                .lessonId("lesson-stable-1")
                .signature(signature())
                .referenceRuntimeId("python-3.12")
                .statement("Gộp các khoảng")
                .languages(new ArrayList<>(List.of(LabLanguage.builder().runtimeId("python-3.12").starterCode("class Solution:").solutionCode("pass").position(0).build())))
                .testCases(new ArrayList<>(List.of(LabTestCase.builder().id("case-1").position(0).input("[[1,3],[2,6]]").expected("[[1,6]]").visible(true).build())))
                .hints(new ArrayList<>(List.of(LabHint.builder().id("hint-1").position(0).body("Sắp xếp trước").build())))
                .build();
    }

    @Test
    void roundTripsADraftWithItsChildren() {
        LabLesson back = mapper.toDomain(mapper.toEntity(lab()));

        assertThat(back.getMode()).isEqualTo(LabMode.FUNCTION);
        assertThat(back.getSignature()).isEqualTo(signature());
        assertThat(back.getLanguages()).singleElement().satisfies(l -> assertThat(l.getRuntimeId()).isEqualTo("python-3.12"));
        assertThat(back.getTestCases()).singleElement().satisfies(c -> {
            assertThat(c.getId()).isEqualTo("case-1");
            assertThat(c.getWeight()).isEqualTo(1);
            assertThat(c.isVisible()).isTrue();
        });
        assertThat(back.getHints()).extracting(LabHint::getBody).containsExactly("Sắp xếp trước");
    }

    @Test
    void updateKeepsTheStoredKeyVersionAndStampsAndReplacesTheChildren() {
        LabLessonJpaEntity stored = mapper.toEntity(lab());
        stored.setVersion(3L);
        LocalDateTime created = LocalDateTime.of(2026, 11, 15, 9, 0);
        stored.setCreatedAt(created);
        List<LabTestCaseRow> storedCases = stored.getTestCases();

        LabLesson edited = lab();
        edited.setLessonId("someone-else");
        edited.setVersion(0L);
        edited.setTestCases(new ArrayList<>(List.of(
                LabTestCase.builder().id("case-2").position(0).input("[]").build(),
                LabTestCase.builder().id("case-3").position(1).input("[[1,2]]").weight(2).build())));
        mapper.update(stored, edited);

        assertThat(stored.getLessonId()).isEqualTo("lesson-stable-1");
        assertThat(stored.getVersion()).isEqualTo(3L);
        assertThat(stored.getCreatedAt()).isEqualTo(created);
        // the collection Hibernate tracks is the one refilled, so the rows are rewritten rather than orphaned
        assertThat(stored.getTestCases()).isSameAs(storedCases).extracting(LabTestCaseRow::getId).containsExactly("case-2", "case-3");
    }

    @Test
    void signatureIsStoredAsJsonAndReadBack() {
        String json = converter.convertToDatabaseColumn(signature());

        assertThat(json).contains("\"functionName\":\"merge\"").contains("\"type\":\"int[][]\"");
        assertThat(converter.convertToEntityAttribute(json)).isEqualTo(signature());
        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToEntityAttribute(null)).isNull();
    }
}
