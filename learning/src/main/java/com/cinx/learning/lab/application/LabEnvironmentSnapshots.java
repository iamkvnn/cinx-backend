package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseRepository;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

/** Freezes an ENVIRONMENT draft into a candidate release, which an instructor's check or test machine runs on. */
@Component
@RequiredArgsConstructor
class LabEnvironmentSnapshots {
    private final LabReleaseRepository releases;
    private final ObjectMapper json;
    private final Clock clock;

    /** The newest release made from exactly this content, or a new candidate with no check yet */
    LabRelease of(LabLesson lab, String userId) {
        return releases.findLatestByContentHash(lab.getLessonId(), lab.getDraftHash()).orElseGet(() -> create(lab, userId, null));
    }

    LabRelease create(LabLesson lab, String userId, com.cinx.learning.lab.domain.LabCheck validation) {
        try {
            return releases.save(LabRelease.builder()
                    .lessonId(lab.getLessonId())
                    .number(releases.findLatest(lab.getLessonId()).map(r -> r.getNumber() + 1).orElse(1))
                    .contentHash(lab.getDraftHash())
                    .bundle(json.writeValueAsString(LabBundle.of(lab)))
                    .status(LabReleaseStatus.CANDIDATE)
                    .validation(validation)
                    .createdBy(userId)
                    .createdAt(LocalDateTime.now(clock))
                    .build());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write a lab bundle", e);
        }
    }
}
