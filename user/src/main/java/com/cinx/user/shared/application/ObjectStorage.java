package com.cinx.user.shared.application;

import java.time.Duration;

/** Port: where uploaded files live (avatars, CVs). Keys are stored on profiles; the public address is derived from them. */
public interface ObjectStorage {
    /** The address a file with this key is served from. */
    String publicUrl(String fileKey);

    /** A short-lived address a client can PUT one file of that content type to. */
    String presignedUploadUrl(String fileKey, String contentType);

    /** A short-lived PUT address for a file that stays private: no public-read ACL; the exact length is signed. */
    String presignedPrivateUploadUrl(String fileKey, String contentType, long contentLength);

    /** A GET address for a private file, valid for {@code ttl}. */
    String presignedDownloadUrl(String fileKey, Duration ttl);

    /** Removes the file; a failure is logged and ignored, since a leftover file harms no one. */
    void deleteObject(String fileKey);
}
