package com.cinx.learning.catalog.domain;

import java.util.List;
import java.util.Optional;

/** Port: where Category rows are stored. */
public interface CategoryRepository {
    void delete(Category entity);
    /** Whether a course or a course draft still points at the category. */
    boolean isInUse(String id);

    List<Category> findAll();

    Optional<Category> findById(String id);

    Category save(Category entity);

    List<Category> findAllById(Iterable<String> ids);
}
