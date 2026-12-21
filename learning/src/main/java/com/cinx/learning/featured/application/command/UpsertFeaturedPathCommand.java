package com.cinx.learning.featured.application.command;

import java.util.List;
import com.cinx.learning.featured.domain.FeaturedPathLesson;

public record UpsertFeaturedPathCommand(
        String name,

        String roleTitle,

        Integer estimatedMonths,

        Integer hoursPerWeek,

        Boolean active,

        List< String> courseIds,

        String description,

        List<  String> outcomes,

        List<FeaturedPathLesson> items
) {
}
