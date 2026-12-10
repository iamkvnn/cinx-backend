package com.cinx.user.shared.application;

import java.util.UUID;

/** Where private CVs are stored: one folder per user, so a key proves whose file it is. */
public final class CvFiles {

    public static final String CONTENT_TYPE = "application/pdf";
    public static final long MAX_BYTES = 5L * 1024 * 1024;
    private static final String PREFIX = "cvs/";

    private CvFiles() {
    }

    public static String newKey(String userId) {
        return PREFIX + userId + "/" + UUID.randomUUID() + ".pdf";
    }

    public static boolean isPrivate(String fileKey) {
        return fileKey != null && fileKey.startsWith(PREFIX);
    }

    public static boolean belongsTo(String fileKey, String userId) {
        return fileKey != null && fileKey.startsWith(PREFIX + userId + "/");
    }
}
