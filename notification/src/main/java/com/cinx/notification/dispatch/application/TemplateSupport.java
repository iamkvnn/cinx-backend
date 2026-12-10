package com.cinx.notification.dispatch.application;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.util.HtmlUtils;

/** What every template builds its message, HTML body and metadata with. */
final class TemplateSupport {
    private TemplateSupport() {
    }

    static NotificationMessage message(NotificationKind kind, String title, String message, String subject, String htmlBody,
                                        String referenceId, String actionUrl, Map<String, Object> metadata) {
        return new NotificationMessage(kind.name(), title, message, subject, htmlBody, referenceId, actionUrl, metadata);
    }

    static String paragraphs(String... lines) {
        StringBuilder builder = new StringBuilder();
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            if (line.startsWith("<a ")) {
                builder.append("<p>").append(line).append("</p>");
            } else {
                builder.append("<p>").append(escape(line)).append("</p>");
            }
        }
        return builder.toString();
    }

    static Map<String, Object> metadata(Object... keyValues) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            if (keyValues[i] != null && keyValues[i + 1] != null) {
                metadata.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
            }
        }
        return metadata;
    }

    static String capitalize(String value) {
        return value.isEmpty() ? value : Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    static String defaultText(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    static String escape(String value) {
        return HtmlUtils.htmlEscape(value);
    }
}
