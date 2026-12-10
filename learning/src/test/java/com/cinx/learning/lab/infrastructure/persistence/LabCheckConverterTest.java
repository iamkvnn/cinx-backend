package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabCaseStatus;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LabCheckConverterTest {
    private final LabCheckConverter converter = new LabCheckConverter();

    @Test
    void aCheckSurvivesTheJsonColumn() {
        LabCheck check = new LabCheck(LabCheckStatus.FAILED,
                List.of(new LabCheck.Issue(LabCheck.IssueCode.REFERENCE_FAILED, "python-3.12", "t2", LabCaseStatus.TIME_LIMIT, null)),
                List.of(new LabCheck.Language("java-21", true,
                        new LabCheck.Result(1, 3, true, 120, null, List.of()),
                        new LabCheck.Result(2, 3, false, 2100, null, List.of(new LabCheck.Failure("t2", LabCaseStatus.WRONG_ANSWER, "[1]"))))),
                LocalDateTime.of(2026, 11, 15, 8, 0), LocalDateTime.of(2026, 11, 15, 8, 1, 30));

        String json = converter.convertToDatabaseColumn(check);

        assertThat(json).contains("\"startedAt\":\"2026-11-15T08:00:00\"");
        assertThat(converter.convertToEntityAttribute(json)).isEqualTo(check);
    }
}
