package com.cinx.learning.catalog.domain;

import java.util.Optional;

/** Port: where InstructorVoice rows are stored, one per user. */
public interface InstructorVoiceRepository {
    Optional<InstructorVoice> findByUserId(String userId);

    Optional<InstructorVoice> findBySampleBuildId(String sampleBuildId);

    /** Inserts or replaces the user's row. */
    InstructorVoice save(InstructorVoice voice);

    void deleteByUserId(String userId);
}
