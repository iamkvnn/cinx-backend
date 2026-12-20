package com.cinx.notification.dispatch.application;

import com.cinx.common.utils.BusinessTime;
import static com.cinx.notification.dispatch.application.NotificationLinks.*;
import static com.cinx.notification.dispatch.application.TemplateSupport.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/** Copy about campus events and thread replies; event times are told on the learners' clock. */
final class CampusTemplates {
    private static final ZoneId CAMPUS_TIME_ZONE = BusinessTime.ZONE;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DAY_MONTH = DateTimeFormatter.ofPattern("dd/MM");

    /** An instructor scheduled a campus event in their zone; their learners hear about it. */
    NotificationMessage campusEventScheduled(String eventId, String zoneId, String zoneTitle, String eventTitle,
                                                    String kind, Instant startsAt) {
        String safeTitle = defaultText(eventTitle, "một sự kiện");
        String zone = defaultText(zoneTitle, "Một khu trên Campus");
        String title = "Sự kiện mới trên Campus";
        String body = zone + " vừa lên lịch " + campusKind(kind) + " \"" + safeTitle + "\"" + campusTime(startsAt)
                + ". Bật nhắc để không bỏ lỡ nhé.";
        return message(NotificationKind.CAMPUS_EVENT_SCHEDULED, title, body, title + " - " + safeTitle, paragraphs(body), eventId,
                campusAction(zoneId), campusMetadata(eventId, zoneId, zone, kind, startsAt));
    }

    /** A campus event the learner set a reminder for starts within 15 minutes. */
    NotificationMessage campusEventReminder(String eventId, String zoneId, String zoneTitle, String eventTitle,
                                                   String kind, Instant startsAt) {
        String safeTitle = defaultText(eventTitle, "Sự kiện bạn hẹn");
        String zone = defaultText(zoneTitle, "Campus");
        String title = "Sự kiện sắp bắt đầu";
        String body = capitalize(campusKind(kind)) + " \"" + safeTitle + "\" ở " + zone + " bắt đầu" + campusTime(startsAt)
                + ". Vào khu thôi!";
        return message(NotificationKind.CAMPUS_EVENT_REMINDER, title, body, title + " - " + safeTitle, paragraphs(body), eventId,
                campusAction(zoneId), campusMetadata(eventId, zoneId, zone, kind, startsAt));
    }

    /** A campus event the learner set a reminder for was edited by its host; the title and time are the new ones. */
    NotificationMessage campusEventChanged(String eventId, String zoneId, String zoneTitle, String eventTitle,
                                                  String kind, Instant startsAt) {
        String safeTitle = defaultText(eventTitle, "Sự kiện bạn hẹn");
        String zone = defaultText(zoneTitle, "Campus");
        String title = "Sự kiện đã đổi";
        String body = capitalize(campusKind(kind)) + " \"" + safeTitle + "\" ở " + zone + " nay diễn ra" + campusTime(startsAt)
                + ". Nhắc hẹn của bạn vẫn còn.";
        return message(NotificationKind.CAMPUS_EVENT_CHANGED, title, body, title + " - " + safeTitle, paragraphs(body), eventId,
                campusAction(zoneId), campusMetadata(eventId, zoneId, zone, kind, startsAt));
    }

    /** A campus event the learner set a reminder for was cancelled by its host. */
    NotificationMessage campusEventCancelled(String eventId, String zoneId, String zoneTitle, String eventTitle,
                                                    Instant startsAt) {
        String safeTitle = defaultText(eventTitle, "Sự kiện bạn hẹn");
        String zone = defaultText(zoneTitle, "Campus");
        String title = "Sự kiện đã bị hủy";
        String body = "Sự kiện \"" + safeTitle + "\" ở " + zone + campusTime(startsAt) + " đã bị hủy.";
        return message(NotificationKind.CAMPUS_EVENT_CANCELLED, title, body, title + " - " + safeTitle, paragraphs(body), eventId,
                campusAction(zoneId), campusMetadata(eventId, zoneId, zone, null, startsAt));
    }

    /** Someone replied to the learner's thread on a zone's or club's board; the link opens the board on that thread. */
    NotificationMessage campusThreadReply(String threadId, String replyId, String placeKind, String placeId,
                                                 String placeTitle, String threadTitle, String replierName) {
        String safeTitle = defaultText(threadTitle, "Bài viết của bạn");
        String name = defaultText(replierName, "Một bạn học");
        String title = "Có trả lời mới trên Campus";
        String post = threadTitle == null || threadTitle.isBlank() ? "bài viết" : "bài \"" + threadTitle + "\"";
        String where = placeTitle == null || placeTitle.isBlank() ? "trên bảng tin Campus" : "ở " + placeTitle;
        String body = name + " vừa trả lời " + post + " của bạn " + where + ".";
        String action = placeId == null || placeId.isBlank() ? "/campus" : "/campus?zone=" + URLEncoder.encode(placeId, StandardCharsets.UTF_8)
                + (threadId == null || threadId.isBlank() ? "" : "&thread=" + URLEncoder.encode(threadId, StandardCharsets.UTF_8));
        return message(NotificationKind.CAMPUS_THREAD_REPLY, title, body, title + " - " + safeTitle, paragraphs(body), threadId, action,
                metadata("threadId", threadId, "replyId", replyId, "placeKind", placeKind, "placeId", placeId, "placeTitle", placeTitle));
    }

    private static Map<String, Object> campusMetadata(String eventId, String zoneId, String zoneTitle, String kind, Instant startsAt) {
        return metadata("eventId", eventId, "zoneId", zoneId, "zoneTitle", zoneTitle, "kind", kind,
                "startsAt", startsAt == null ? null : startsAt.toString());
    }

    private static String campusKind(String kind) {
        return switch (kind == null ? "" : kind) {
            case "quiz" -> "quiz";
            case "lecture" -> "buổi giảng";
            case "meetup" -> "buổi giao lưu";
            default -> "sự kiện";
        };
    }

    /** " lúc 20:00 thứ Sáu 14/11" in Vietnam time, or nothing when the time is unknown. */
    private static String campusTime(Instant startsAt) {
        if (startsAt == null) {
            return "";
        }
        ZonedDateTime local = startsAt.atZone(CAMPUS_TIME_ZONE);
        String weekday = switch (local.getDayOfWeek()) {
            case MONDAY -> "thứ Hai";
            case TUESDAY -> "thứ Ba";
            case WEDNESDAY -> "thứ Tư";
            case THURSDAY -> "thứ Năm";
            case FRIDAY -> "thứ Sáu";
            case SATURDAY -> "thứ Bảy";
            case SUNDAY -> "Chủ nhật";
        };
        return " lúc " + CLOCK.format(local) + " " + weekday + " " + DAY_MONTH.format(local);
    }
}
