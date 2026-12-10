package com.cinx.learning.catalog.application.command;

import com.cinx.learning.catalog.application.LessonStyleSpec;

/** The layout index each scene kind uses in a template. */
public record SaveTemplateMappingCommand(LessonStyleSpec.Mapping mapping) {
}
