package com.cinx.notification.notification.infrastructure.messaging.event.user;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * user.instructor.verified, .rejected and .terminated v1 share this shape: ids and facts only, the email is worded here.
 * The reason fields are set on terminated only.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class InstructorDecisionEvent {
    private String userId;
    private String email;
    private String name;
    private String reasonType;
    private String reasonDetail;
}
