package com.cinx.learning.assessment.application;

import com.cinx.learning.assessment.domain.AssignmentSubmissionAttachment;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SubmissionFilesTest {
    private static AssignmentSubmissionAttachment file(String name, Long size) {
        return AssignmentSubmissionAttachment.builder().fileName(name).fileSize(size).build();
    }

    @Test
    void onlyASmallEnoughPdfIsReadByTheAssistant() {
        assertThat(SubmissionFiles.isPdf(file("Report.PDF", 10L))).isTrue();
        assertThat(SubmissionFiles.isPdf(file("report.pdf", SubmissionFiles.MAX_PDF_BYTES + 1))).isFalse();
        assertThat(SubmissionFiles.isPdf(file("report.pdf", null))).isFalse();
        assertThat(SubmissionFiles.isPdf(file("report.txt", 10L))).isFalse();
        assertThat(SubmissionFiles.isPdf(file(null, 10L))).isFalse();
    }
}
