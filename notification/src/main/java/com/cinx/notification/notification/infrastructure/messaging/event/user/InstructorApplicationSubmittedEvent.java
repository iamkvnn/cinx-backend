package com.cinx.notification.notification.infrastructure.messaging.event.user;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** user.instructor.application.submitted: who applied; the reviewers to tell are looked up in auth. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class InstructorApplicationSubmittedEvent {
    private String userId;
    private String email;
}
