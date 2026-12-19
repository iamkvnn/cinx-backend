package com.cinx.learning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.cinx.learning.enrollment.application.EnrollmentAccessService;
import com.cinx.learning.enrollment.application.EntitlementService;
import com.cinx.learning.enrollment.infrastructure.messaging.CommerceOrderPaidListener;
import com.cinx.learning.enrollment.infrastructure.messaging.event.CommerceOrderPaid;
import com.cinx.learning.learningpath.application.ILearningPathService;
import com.cinx.learning.progress.application.ILearningProgressService;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** A paid order enrols the learner once, however often the event is delivered (F-02, F-03, NFR-15). */
class EnrollmentFlowIT extends AbstractMySqlContainerTest {
    @Autowired CommerceOrderPaidListener listener;
    @Autowired EntitlementService entitlements;
    @Autowired EnrollmentAccessService access;
    @MockitoBean ILearningProgressService progress;
    @MockitoBean ILearningPathService paths;

    @Test
    void paidEventGrantsAccessAndARepeatedDeliveryChangesNothing() {
        String user = id("user");
        String course = id("course");
        var event = new CommerceOrderPaid(id("event"), id("order"), user, new BigDecimal("100000"),
                List.of(new CommerceOrderPaid.Item(course, "IT course", new BigDecimal("100000"))));

        listener.consume(event);
        listener.consume(event);

        assertThat(access.hasActiveEnrollment(user, course)).isTrue();
        assertThat(access.isEntitled(user, course)).isTrue();
        assertThat(access.userIdsOfCourse(course)).containsExactly(user);
        verify(progress, times(1)).createCourseProgress(user, course);
    }

    @Test
    void anotherOrderForTheSameCourseDoesNotCreateASecondEnrolment() {
        String user = id("user");
        String course = id("course");

        assertThat(entitlements.grant(id("order"), user, course)).isTrue();
        assertThat(entitlements.grant(id("order"), user, course)).isFalse();

        assertThat(access.userIdsOfCourse(course)).containsExactly(user);
    }

    @Test
    void aLearnerWithoutAGrantHasNoAccess() {
        assertThat(access.hasActiveEnrollment(id("user"), id("course"))).isFalse();
        assertThat(access.isEntitled(id("user"), id("course"))).isFalse();
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }
}
