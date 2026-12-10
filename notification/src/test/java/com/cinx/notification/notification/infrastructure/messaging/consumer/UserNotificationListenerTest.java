package com.cinx.notification.notification.infrastructure.messaging.consumer;

import com.cinx.common.dto.ApiResponse;
import com.cinx.notification.dispatch.application.INotificationDispatchService;
import com.cinx.notification.notification.infrastructure.client.IdentityClient;
import com.cinx.notification.dispatch.application.NotificationFormatter;
import com.cinx.notification.notification.infrastructure.messaging.context.NotificationContext;
import com.cinx.notification.shared.infrastructure.messaging.IdempotencyService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class UserNotificationListenerTest {
    @Test
    void projectionOnlyUserEventIsAcknowledgedWithoutDispatch() throws Exception {
        INotificationDispatchService dispatch = mock(INotificationDispatchService.class);
        IdempotencyService idempotency = mock(IdempotencyService.class);
        Channel channel = mock(Channel.class);
        UserNotificationListener listener = listener(dispatch, idempotency);

        listener.handleUserEvent(
                Map.of("payload", Map.of("userId", "user-1")),
                channel,
                11L,
                "user.preference.updated",
                "message-2");

        verify(dispatch, never()).dispatch(any());
        verify(idempotency).markSuccess("message-2");
        verify(channel).basicAck(11L, false);
    }

    @Test
    void friendEventCopyIsAckedWithoutTouchingTheSharedInbox() throws Exception {
        INotificationDispatchService dispatch = mock(INotificationDispatchService.class);
        IdempotencyService idempotency = mock(IdempotencyService.class);
        Channel channel = mock(Channel.class);
        UserNotificationListener listener = listener(dispatch, idempotency);

        listener.handleUserEvent(Map.of("requestId", "r-1"), channel, 12L, "user.friend.requested", "message-3");

        verify(dispatch, never()).dispatch(any());
        verifyNoInteractions(idempotency);
        verify(channel).basicAck(12L, false);
    }

    @Test
    void verifiedInstructorEventIsWordedHereAndMailedToTheEventEmail() throws Exception {
        INotificationDispatchService dispatch = mock(INotificationDispatchService.class);
        IdempotencyService idempotency = mock(IdempotencyService.class);
        Channel channel = mock(Channel.class);

        listener(dispatch, idempotency).handleUserEvent(
                Map.of("userId", "user-1", "role", "INSTRUCTOR", "email", "ins@example.com", "name", "Lan"),
                channel, 13L, "user.instructor.verified", "message-4");

        Map<String, Object> email = sentEmail(dispatch);
        assertThat(email).containsEntry("to", "ins@example.com")
                .containsEntry("subject", "Chúc mừng bạn đã trở thành giảng viên!");
        assertThat(plain(email)).contains("Xin chào Lan,");
        verify(idempotency).markSuccess("message-4");
        verify(channel).basicAck(13L, false);
    }

    @Test
    void rejectedInstructorEventSendsTheRejectionMail() throws Exception {
        INotificationDispatchService dispatch = mock(INotificationDispatchService.class);

        listener(dispatch, mock(IdempotencyService.class)).handleUserEvent(
                Map.of("userId", "user-1", "email", "ins@example.com", "name", "Lan"),
                mock(Channel.class), 14L, "user.instructor.rejected", "message-5");

        assertThat(sentEmail(dispatch)).containsEntry("subject", "Thông báo về việc xác minh giảng viên");
    }

    @Test
    void terminatedInstructorEventCarriesTheReasonIntoTheMail() throws Exception {
        INotificationDispatchService dispatch = mock(INotificationDispatchService.class);

        listener(dispatch, mock(IdempotencyService.class)).handleUserEvent(
                Map.of("userId", "user-1", "email", "ins@example.com", "name", "Lan",
                        "reasonType", "POLICY_VIOLATION", "reasonDetail", "Repeated violations"),
                mock(Channel.class), 15L, "user.instructor.terminated", "message-6");

        Map<String, Object> email = sentEmail(dispatch);
        assertThat(email).containsEntry("subject", "Thông báo về việc chấm dứt hợp tác giảng dạy");
        assertThat(plain(email)).contains("Ly do: POLICY_VIOLATION").contains("Chi tiet: Repeated violations");
    }

    @Test
    void instructorEventWithoutAnEmailIsNackedNotDropped() throws Exception {
        INotificationDispatchService dispatch = mock(INotificationDispatchService.class);
        IdempotencyService idempotency = mock(IdempotencyService.class);
        Channel channel = mock(Channel.class);

        listener(dispatch, idempotency).handleUserEvent(
                Map.of("userId", "user-1"), channel, 16L, "user.instructor.verified", "message-7");

        verify(dispatch, never()).dispatch(any());
        verify(idempotency, never()).markSuccess(any());
        verify(channel).basicNack(16L, false, false);
    }

    @Test
    void submittedApplicationReachesTheReviewersInAppAndPush() throws Exception {
        INotificationDispatchService dispatch = mock(INotificationDispatchService.class);
        IdentityClient identity = mock(IdentityClient.class);
        when(identity.getInstructorReviewerUserIds()).thenReturn(ApiResponse.success("ok", List.of("admin-1", "ops-1")));

        new UserNotificationListener(dispatch, mock(IdempotencyService.class), new NotificationFormatter(), new ObjectMapper(), identity)
                .handleUserEvent(Map.of("userId", "user-1", "email", "ins@example.com", "cvUrl", "https://cdn/cv.pdf"),
                        mock(Channel.class), 17L, "user.instructor.application.submitted", "message-8");

        ArgumentCaptor<NotificationContext> context = ArgumentCaptor.forClass(NotificationContext.class);
        verify(dispatch).dispatch(context.capture());
        assertThat(context.getValue().channels()).containsExactly("IN_APP", "PUSH");
        assertThat(context.getValue().inAppPayload())
                .containsEntry("userIds", List.of("admin-1", "ops-1"))
                .containsEntry("title", "Có một giảng viên mới cần được xác minh!")
                .containsEntry("message", "Xin chào, có một giảng viên mới đã đăng ký và cần được xác minh. "
                        + "Vui lòng kiểm tra và xác minh hồ sơ của giảng viên này để họ có thể bắt đầu tạo khóa học.");
        assertThat(context.getValue().pushPayload()).containsEntry("userIds", List.of("admin-1", "ops-1"))
                .containsEntry("data", Map.of());
    }

    @Test
    void submittedApplicationWithNoReviewersIsAckedWithoutDispatch() throws Exception {
        INotificationDispatchService dispatch = mock(INotificationDispatchService.class);
        IdentityClient identity = mock(IdentityClient.class);
        when(identity.getInstructorReviewerUserIds()).thenReturn(ApiResponse.success("ok", List.of()));
        Channel channel = mock(Channel.class);

        new UserNotificationListener(dispatch, mock(IdempotencyService.class), new NotificationFormatter(), new ObjectMapper(), identity)
                .handleUserEvent(Map.of("userId", "user-1"), channel, 18L, "user.instructor.application.submitted", "message-9");

        verify(dispatch, never()).dispatch(any());
        verify(channel).basicAck(18L, false);
    }

    @Test
    void submittedApplicationIsNackedWhenAuthCannotBeReached() throws Exception {
        INotificationDispatchService dispatch = mock(INotificationDispatchService.class);
        IdentityClient identity = mock(IdentityClient.class);
        when(identity.getInstructorReviewerUserIds()).thenThrow(new IllegalStateException("auth down"));
        Channel channel = mock(Channel.class);

        new UserNotificationListener(dispatch, mock(IdempotencyService.class), new NotificationFormatter(), new ObjectMapper(), identity)
                .handleUserEvent(Map.of("userId", "user-1"), channel, 19L, "user.instructor.application.submitted", "message-10");

        verify(dispatch, never()).dispatch(any());
        verify(channel).basicNack(19L, false, false);
    }

    private UserNotificationListener listener(INotificationDispatchService dispatch, IdempotencyService idempotency) {
        return new UserNotificationListener(dispatch, idempotency, new NotificationFormatter(), new ObjectMapper(), mock(IdentityClient.class));
    }

    private Map<String, Object> sentEmail(INotificationDispatchService dispatch) {
        ArgumentCaptor<NotificationContext> context = ArgumentCaptor.forClass(NotificationContext.class);
        verify(dispatch).dispatch(context.capture());
        assertThat(context.getValue().channels()).containsExactly("EMAIL");
        return context.getValue().emailPayload();
    }

    private String plain(Map<String, Object> email) {
        return org.springframework.web.util.HtmlUtils.htmlUnescape((String) email.get("body"));
    }
}
