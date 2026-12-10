package com.cinx.learning.lab.application;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

/** What other features may read of LAB lessons. */
public interface LabLookup {
    /** The lessons among these whose lab has a published release: what learners can open */
    Set<String> released(Collection<String> lessonIds);

    /** Estimated minutes by lesson, for the lessons among these that have a lab */
    Map<String, Integer> estimatedMinutes(Collection<String> lessonIds);
}
