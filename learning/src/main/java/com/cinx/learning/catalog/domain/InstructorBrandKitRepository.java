package com.cinx.learning.catalog.domain;

import java.util.Optional;

/** Port: where InstructorBrandKit rows are stored, one per user. */
public interface InstructorBrandKitRepository {
    Optional<InstructorBrandKit> findByUserId(String userId);

    /** Inserts or replaces the user's row. */
    InstructorBrandKit save(InstructorBrandKit kit);
}
