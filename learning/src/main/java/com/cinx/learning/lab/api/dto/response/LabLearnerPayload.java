package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/** What {@code GET …/labs/{lessonId}} answers: a CODE lab's view, a PROJECT's or an ENVIRONMENT's, which carry {@code kind}; a body without {@code kind} is a CODE lab's. */
@Schema(oneOf = {LabLearnerResponse.class, LabProjectViewResponse.class, LabEnvironmentViewResponse.class})
public interface LabLearnerPayload {
}
