package com.cinx.learning.catalog.domain;

import java.util.List;
import java.util.Optional;

/** Port: where the PowerPoint templates of brand kits are stored. */
public interface InstructorBrandTemplateRepository {
    Optional<InstructorBrandTemplate> findById(String id);

    /** A user's templates, oldest first. */
    List<InstructorBrandTemplate> findByUserId(String userId);

    long countByUserId(String userId);

    InstructorBrandTemplate save(InstructorBrandTemplate template);

    void deleteById(String id);
}
