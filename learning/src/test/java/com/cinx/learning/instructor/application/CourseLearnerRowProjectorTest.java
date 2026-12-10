package com.cinx.learning.instructor.application;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.cinx.learning.instructor.application.query.CourseLearnersView.CertificateState;
import com.cinx.learning.shared.domain.CertificateStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CourseLearnerRowProjectorTest {
    @Mock CourseLearnerRows rows;
    @InjectMocks CourseLearnerRowProjector projector;

    @Test
    void aProgressChangeWritesTheCountsAndTreatsMissingOnesAsZero() {
        projector.progressChanged("c1", "u1", null, 12, 7.5);

        verify(rows).progress("c1", "u1", 0, 12, 7.5);
    }

    @Test
    void aCertificateStatusBecomesTheStateTheListShows() {
        projector.certificateChanged("c1", "u1", "r1", CertificateStatus.APPROVED);
        projector.certificateChanged("c1", "u2", "r2", CertificateStatus.REJECTED);

        verify(rows).certificate("c1", "u1", CertificateState.ISSUED, "r1");
        verify(rows).certificate("c1", "u2", CertificateState.REJECTED, "r2");
    }

    @Test
    void aFailingReadModelNeverFailsTheWriteThatToldIt() {
        doThrow(new IllegalStateException("store down")).when(rows).progress(anyString(), anyString(), anyInt(), anyInt(), any());

        assertThatCode(() -> projector.progressChanged("c1", "u1", 1, 2, null)).doesNotThrowAnyException();
    }

    @Test
    void aChangeWithoutACourseOrALearnerIsIgnored() {
        projector.activityRecorded(null, "u1", null, 10);

        verifyNoInteractions(rows);
    }

    @Test
    void theMigrationBackfillsOneRowPerEntitlementAndLeavesNamesToTheFirstRead() throws Exception {
        String sql = Files.readString(Path.of("src", "main", "resources", "db", "migration", "V48__course_learner_row.sql"));

        org.assertj.core.api.Assertions.assertThat(sql).contains("UNIQUE KEY uk_course_learner_row (course_id, user_id)",
                "FROM course_entitlement e", "CONCAT(e.course_id, ':', e.user_id)",
                "WHEN c.status = 'APPROVED' THEN 'ISSUED'", "GROUP BY user_id, course_id");
        org.assertj.core.api.Assertions.assertThat(sql.substring(sql.indexOf("INSERT INTO"), sql.indexOf("SELECT CONCAT")))
                .doesNotContain("name");
    }
}
