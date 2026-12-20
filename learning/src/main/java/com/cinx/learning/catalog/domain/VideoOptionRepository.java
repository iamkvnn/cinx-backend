package com.cinx.learning.catalog.domain;


/** Port: where VideoOption rows are stored. */
public interface VideoOptionRepository {
    /** Updates existing answer rows in place; new and removed rows are synchronized by the parent question. */
    void updateAll(Iterable<VideoOption> entities);
}
