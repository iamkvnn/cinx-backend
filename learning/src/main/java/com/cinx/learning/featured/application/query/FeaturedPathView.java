package com.cinx.learning.featured.application.query;

import java.util.List;
import com.cinx.learning.featured.domain.FeaturedPathLesson;

public record FeaturedPathView(
        String id,
        String name,
        String roleTitle,
        Integer estimatedMonths,
        Integer hoursPerWeek,
        Integer sortOrder,
        Boolean active,
        List<Course> courses,
        String description,
        List<String> outcomes,
        List<FeaturedPathLesson> items
) {
    public record Course(
            String id,
            String title,
            String thumbnailUrl
    ) {
    }
}
