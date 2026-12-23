package com.cinx.learning.assessment.application;

import com.cinx.learning.assessment.domain.AssignmentSubmissionAttachment;

import java.util.Locale;
import java.util.Set;

/** Which submitted files the grading screen may show as text. */
final class SubmissionFiles {
    static final long MAX_TEXT_BYTES = 512L * 1024;
    static final long MAX_PDF_BYTES = 25L * 1024 * 1024;
    private static final Set<String> TEXT_TYPES = Set.of("application/json", "application/x-yaml", "application/yaml", "application/xml");
    private static final Set<String> TEXT_EXTENSIONS = Set.of(".yaml", ".yml", ".json", ".md", ".txt", ".java", ".ts", ".tsx", ".js",
            ".jsx", ".py", ".sql", ".xml", ".properties", ".dockerfile", ".env.example", ".html", ".css", ".sh", ".go", ".kt");

    private SubmissionFiles() {
    }

    /** Text the viewer can show inline: by content type or by file extension, and small enough. */
    static boolean isTextReadable(AssignmentSubmissionAttachment attachment) {
        return isTextType(attachment.getFileName(), attachment.getFileType())
                && attachment.getFileSize() != null
                && attachment.getFileSize() <= MAX_TEXT_BYTES;
    }

    /** A PDF small enough for the assistant to read; the grading screen still shows it as a PDF, not as text. */
    static boolean isPdf(AssignmentSubmissionAttachment attachment) {
        String name = attachment.getFileName() == null ? "" : attachment.getFileName().toLowerCase(Locale.ROOT);
        return name.endsWith(".pdf") && attachment.getFileSize() != null && attachment.getFileSize() <= MAX_PDF_BYTES;
    }

    static boolean isTextType(String fileName, String fileType) {
        String type = fileType == null ? "" : fileType.toLowerCase(Locale.ROOT);
        if (type.startsWith("text/") || TEXT_TYPES.contains(type)) {
            return true;
        }
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return name.equals("dockerfile") || TEXT_EXTENSIONS.stream().anyMatch(name::endsWith);
    }
}
