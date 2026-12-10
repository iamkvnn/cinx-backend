package com.cinx.commerce.subscription.application;

import java.time.LocalDateTime;
import java.util.Optional;

/** Port: the grants fingerprint of each plan version as of its subscribers' last published snapshots. */
public interface EntitlementFingerprints {
    Optional<String> find(String planVersionId);

    void save(String planVersionId, String fingerprint, LocalDateTime republishedAt);
}
