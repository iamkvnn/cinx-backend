package com.cinx.reporting.reporting.infrastructure.messaging;

import com.cinx.reporting.reporting.infrastructure.persistence.AccountProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.CourseTitleProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.EnrollmentProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderLineProjectionRepository;
import com.cinx.reporting.shared.infrastructure.messaging.InboxMessageRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderProjectionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.Map;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

class ReportingEventListenerTest {
    @Test
    void duplicateInboxInsertDoesNotUpdateAccountProjection() {
        AccountProjectionRepository accounts = mock(AccountProjectionRepository.class);
        OrderProjectionRepository orders = mock(OrderProjectionRepository.class);
        EnrollmentProjectionRepository enrollments = mock(EnrollmentProjectionRepository.class);
        InboxMessageRepository inbox = mock(InboxMessageRepository.class);
        ReportingEventListener listener = new ReportingEventListener(accounts, orders, enrollments,
                mock(OrderLineProjectionRepository.class), mock(CourseTitleProjectionRepository.class), inbox);
        when(inbox.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate event"));

        listener.auth(Map.of("userId", "user-1", "status", "ACTIVE"), "event-1");

        verifyNoInteractions(accounts, orders, enrollments);
    }

    @Test
    void authorizationSnapshotOnlyAppliesALaterChange() {
        AccountProjectionRepository accounts = mock(AccountProjectionRepository.class);
        OrderProjectionRepository orders = mock(OrderProjectionRepository.class);
        EnrollmentProjectionRepository enrollments = mock(EnrollmentProjectionRepository.class);
        InboxMessageRepository inbox = mock(InboxMessageRepository.class);
        ReportingEventListener listener = new ReportingEventListener(accounts, orders, enrollments,
                mock(OrderLineProjectionRepository.class), mock(CourseTitleProjectionRepository.class), inbox);
        var account = com.cinx.reporting.reporting.infrastructure.persistence.AccountProjection.builder()
                .userId("user-1").status("ACTIVE").changedAt(java.time.LocalDateTime.of(2026, 8, 1, 0, 0)).build();
        when(accounts.findById("user-1")).thenReturn(Optional.of(account));

        listener.auth(Map.of("userId", "user-1", "status", "BANNED", "roles", List.of("LEARNER"),
                "changedAt", "2026-07-31T23:59:59Z"), "event-older");
        verify(accounts, never()).save(any());

        listener.auth(Map.of("userId", "user-1", "status", "BANNED", "roles", List.of("LEARNER"),
                "changedAt", "2026-08-01T00:00:01.250Z"), "event-newer");
        verify(accounts).save(account);
        org.assertj.core.api.Assertions.assertThat(account.getChangedAt())
                .isEqualTo(java.time.LocalDateTime.of(2026, 8, 1, 0, 0, 1, 250_000_000));
        org.assertj.core.api.Assertions.assertThat(account.getStatus()).isEqualTo("BANNED");
    }

    @Test
    void aPaidOrderStoresItsLinesAndThePlatformShare() {
        OrderProjectionRepository orders = mock(OrderProjectionRepository.class);
        OrderLineProjectionRepository lines = mock(OrderLineProjectionRepository.class);
        ReportingEventListener listener = new ReportingEventListener(mock(AccountProjectionRepository.class), orders,
                mock(EnrollmentProjectionRepository.class), lines, mock(CourseTitleProjectionRepository.class), mock(InboxMessageRepository.class));
        when(orders.findById("o1")).thenReturn(Optional.empty());

        listener.commerce(Map.of("orderId", "o1", "userId", "u1", "totalAmount", "170", "originalAmount", "200", "discountAmount", "30",
                "items", List.of(
                        Map.of("courseId", "c1", "title", "A", "price", "100", "allocatedAmount", "70", "platformFeePercent", "30"),
                        Map.of("courseId", "c2", "title", "B", "price", "100", "allocatedAmount", "100", "platformFeePercent", "30"))), "e1");

        var saved = org.mockito.ArgumentCaptor.forClass(com.cinx.reporting.reporting.infrastructure.persistence.OrderProjection.class);
        verify(orders).save(saved.capture());
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getStatus()).isEqualTo("PAID");
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getPlatformFee()).isEqualByComparingTo("51.00");
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getPaidAt()).isNotNull();
        verify(lines, org.mockito.Mockito.times(2)).save(any());
    }

    @Test
    void aPaidOrderIsNotTakenBackToPending() {
        OrderProjectionRepository orders = mock(OrderProjectionRepository.class);
        ReportingEventListener listener = new ReportingEventListener(mock(AccountProjectionRepository.class), orders,
                mock(EnrollmentProjectionRepository.class), mock(OrderLineProjectionRepository.class),
                mock(CourseTitleProjectionRepository.class), mock(InboxMessageRepository.class));
        var paid = com.cinx.reporting.reporting.infrastructure.persistence.OrderProjection.builder().orderId("o1").status("PAID").build();
        when(orders.findById("o1")).thenReturn(Optional.of(paid));

        listener.orderStatus(Map.of("orderId", "o1", "userId", "u1", "totalAmount", "100", "status", "PENDING"), "e2");

        verify(orders, never()).save(any());
    }
}
