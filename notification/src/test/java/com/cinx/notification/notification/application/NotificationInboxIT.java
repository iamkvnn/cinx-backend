package com.cinx.notification.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cinx.common.exception.NotFoundException;
import com.cinx.common.paging.PageQuery;
import com.cinx.notification.AbstractMySqlContainerTest;
import com.cinx.notification.notification.application.command.SendNotificationCommand;
import com.cinx.notification.notification.application.query.NotificationCounts;
import com.cinx.notification.notification.application.query.UserNotificationView;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * A user's inbox over real MySQL: search and filters, counts, read state, ownership and delete. Notifications are
 * stored through the service; nothing is mocked.
 */
@Transactional
class NotificationInboxIT extends AbstractMySqlContainerTest {
    @Autowired NotificationService service;
    @Autowired EntityManager em;

    @Test
    @Tag("TC-NOTI-03-01")
    void filtersByTypeReadStateAndTextCombineAndOnlyReturnTheCallersRows() {
        String me = id("me");
        String other = id("other");
        send("Course approved", "Your course is live", "COURSE", me, other);
        send("Order paid", "Thanks for your order", "PAYMENT", me);
        send("Course rejected", "See the notes", "COURSE", me);
        service.toggleRead(me, page(me, null, null, null).get(0).id());
        em.flush();
        em.clear();

        assertThat(service.getNotifications(me, null, null, null, 1, 10, null).totalElements()).isEqualTo(3);
        assertThat(service.getNotifications(me, null, null, "COURSE", 1, 10, null).totalElements()).isEqualTo(2);
        assertThat(service.getNotifications(me, null, false, "COURSE", 1, 10, null).content())
                .allSatisfy(n -> assertThat(n.read()).isFalse());
        assertThat(service.getNotifications(me, "approved", null, null, 1, 10, null).content())
                .extracting(UserNotificationView::title).containsExactly("Course approved");
        assertThat(service.getNotifications(other, null, null, null, 1, 10, null).totalElements()).isEqualTo(1);
    }

    @Test
    @Tag("TC-NOTI-03-01")
    void aBlankTypeIsTreatedAsNoFilterAndAPaddedTypeIsTrimmed() {
        String me = id("me");
        send("A", "a", "COURSE", me);
        send("B", "b", "PAYMENT", me);
        em.flush();
        em.clear();

        assertThat(service.getNotifications(me, null, null, "   ", 1, 10, null).totalElements()).isEqualTo(2);
        assertThat(service.getNotifications(me, null, null, " PAYMENT ", 1, 10, null).content())
                .extracting(UserNotificationView::title).containsExactly("B");
    }

    @Test
    @Tag("TC-NOTI-03-01")
    void aNonMatchingSearchReturnsAnEmptyPageNotAnError() {
        String me = id("me");
        send("Hello", "world", "SYSTEM", me);
        em.flush();
        em.clear();

        var result = service.getNotifications(me, "no-such-text", null, null, 1, 10, null);

        assertThat(result.content()).isEmpty();
        assertThat(result.totalElements()).isZero();
    }

    @Test
    @Tag("TC-NOTI-03-01")
    void countsAddUpPerTypeAndTrackTheUnreadPart() {
        String me = id("me");
        send("A", "a", "COURSE", me);
        send("B", "b", "COURSE", me);
        send("C", "c", "PAYMENT", me);
        service.toggleRead(me, page(me, null, "PAYMENT", null).get(0).id());
        em.flush();
        em.clear();

        NotificationCounts counts = service.getCounts(me);

        assertThat(counts.total()).isEqualTo(3);
        assertThat(counts.unread()).isEqualTo(2);
        assertThat(counts.byType()).containsEntry("COURSE", 2L).containsEntry("PAYMENT", 1L);
        assertThat(service.countUnreadNotifications(me)).isEqualTo(2);
    }

    @Test
    @Tag("TC-NOTI-02-01")
    void togglingReadTwiceReturnsToUnread() {
        String me = id("me");
        send("A", "a", "COURSE", me);
        String rowId = page(me, null, null, null).get(0).id();

        service.toggleRead(me, rowId);
        em.flush();
        em.clear();
        assertThat(page(me, null, null, null).get(0).read()).isTrue();

        service.toggleRead(me, rowId);
        em.flush();
        em.clear();
        assertThat(page(me, null, null, null).get(0).read()).isFalse();
    }

    @Test
    @Tag("TC-NOTI-02-01")
    void anotherUsersNotificationAndAMissingOneAreBothNotFoundAndNothingChanges() {
        String owner = id("owner");
        String intruder = id("intruder");
        send("A", "a", "COURSE", owner);
        UserNotificationView row = page(owner, null, null, null).get(0);

        assertThatThrownBy(() -> service.toggleRead(intruder, row.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.toggleRead(owner, "missing-" + UUID.randomUUID())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.deleteNotification(intruder, row.id())).isInstanceOf(NotFoundException.class);
        em.flush();
        em.clear();

        UserNotificationView after = page(owner, null, null, null).get(0);
        assertThat(after.read()).isFalse();
    }

    @Test
    @Tag("TC-NOTI-02-02")
    void markAllReadAndUnreadOnlyTouchTheCallersRows() {
        String me = id("me");
        String other = id("other");
        send("A", "a", "COURSE", me, other);
        send("B", "b", "COURSE", me, other);

        service.markAllAsRead(me);
        em.flush();
        em.clear();

        assertThat(service.countUnreadNotifications(me)).isZero();
        assertThat(service.countUnreadNotifications(other)).isEqualTo(2);

        service.markAllAsUnread(me);
        em.flush();
        em.clear();

        assertThat(service.countUnreadNotifications(me)).isEqualTo(2);
    }

    @Test
    @Tag("TC-NOTI-02-02")
    void markAllReadWithAnEmptyInboxIsANoOp() {
        String me = id("me");

        service.markAllAsRead(me);

        assertThat(service.getCounts(me)).isEqualTo(new NotificationCounts(0, 0, java.util.Map.of()));
    }

    @Test
    @Tag("TC-NOTI-02-01")
    void deletingARowRemovesItOnlyForItsOwnerAndASecondDeleteIsNotFound() {
        String me = id("me");
        String other = id("other");
        send("A", "a", "COURSE", me, other);
        String rowId = page(me, null, null, null).get(0).id();

        service.deleteNotification(me, rowId);
        em.flush();
        em.clear();

        assertThat(service.getNotifications(me, null, null, null, 1, 10, null).totalElements()).isZero();
        assertThat(service.getNotifications(other, null, null, null, 1, 10, null).totalElements()).isEqualTo(1);
        assertThatThrownBy(() -> service.deleteNotification(me, rowId)).isInstanceOf(NotFoundException.class);
    }

    @Test
    @Tag("TC-NOTI-03-01")
    void aPageBeyondTheLastIsEmptyButKeepsTheTotal() {
        String me = id("me");
        for (int i = 0; i < 3; i++) {
            send("N" + i, "m", "COURSE", me);
        }
        em.flush();
        em.clear();

        var result = service.getNotifications(me, null, null, null, 3, 2, null);

        assertThat(result.content()).isEmpty();
        assertThat(result.totalElements()).isEqualTo(3);
        assertThat(result.totalPages()).isEqualTo(2);
        assertThatThrownBy(() -> new PageQuery(0, 10, null)).isInstanceOf(com.cinx.common.exception.BadRequestException.class);
    }

    private List<UserNotificationView> page(String user, String query, String type, Boolean isRead) {
        em.flush();
        em.clear();
        return service.getNotifications(user, query, isRead, type, 1, 50, null).content();
    }

    private void send(String title, String message, String type, String... users) {
        service.sendNotification(new SendNotificationCommand(title, message, type, null, null, null, List.of(users)));
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }
}
