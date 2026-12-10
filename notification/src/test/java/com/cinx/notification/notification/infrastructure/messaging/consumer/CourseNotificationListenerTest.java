package com.cinx.notification.notification.infrastructure.messaging.consumer;

import com.cinx.common.dto.ApiResponse;
import com.cinx.notification.dispatch.application.INotificationDispatchService;
import com.cinx.notification.dispatch.application.NotificationFormatter;
import com.cinx.notification.notification.infrastructure.client.CourseClient;
import com.cinx.notification.notification.infrastructure.client.EnrollmentClient;
import com.cinx.notification.notification.infrastructure.client.UserClient;
import com.cinx.notification.notification.infrastructure.client.dto.user.UserDto;
import com.cinx.notification.notification.infrastructure.messaging.context.NotificationContext;
import com.cinx.notification.notification.infrastructure.messaging.event.course.CourseContentPublishedEvent;
import com.cinx.notification.shared.infrastructure.messaging.IdempotencyService;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The course-published email reads its learners from the user service in batches, never one call per learner. */
@ExtendWith(MockitoExtension.class)
class CourseNotificationListenerTest {
    @Mock EnrollmentClient enrollmentClient;
    @Mock CourseClient courseClient;
    @Mock UserClient userClient;
    @Mock INotificationDispatchService dispatchService;
    @Mock IdempotencyService idempotencyService;
    @Spy NotificationFormatter notificationFormatter = new NotificationFormatter();
    @Mock Channel channel;
    @InjectMocks CourseNotificationListener listener;

    @Test
    void learnersAreReadAHundredAtATimeAndOnlyThoseWithAnAddressAreMailed() throws Exception {
        List<String> learners = IntStream.range(0, 150).mapToObj(i -> "u" + i).toList();
        when(enrollmentClient.getUserIdsEnrolledInCourse("c1")).thenReturn(ApiResponse.success("ok", learners));
        when(userClient.getUsersByIds(anyList())).thenAnswer(call -> ApiResponse.success("ok",
                call.<List<String>>getArgument(0).stream()
                        .map(id -> new UserDto(id, "Name", id.equals("u0") ? null : id + "@example.com")).toList()));

        listener.handleCourseContentPublished(new CourseContentPublishedEvent("c1", "Course"), channel, 7L, "m1");

        ArgumentCaptor<List<String>> batches = ArgumentCaptor.forClass(List.class);
        verify(userClient, times(2)).getUsersByIds(batches.capture());
        assertThat(batches.getAllValues()).extracting(List::size).containsExactly(100, 50);
        verify(userClient, never()).getUserById(any());
        ArgumentCaptor<NotificationContext> sent = ArgumentCaptor.forClass(NotificationContext.class);
        verify(dispatchService, atLeastOnce()).dispatch(sent.capture());
        assertThat(sent.getAllValues().stream().filter(c -> c.channels().contains("EMAIL")).count()).isEqualTo(149);
        verify(channel).basicAck(7L, false);
    }
}
