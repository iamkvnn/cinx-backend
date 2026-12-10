package com.cinx.learning.catalog.api.mapper;

import com.cinx.learning.catalog.api.dto.request.SaveLessonStyleRequest;
import com.cinx.learning.catalog.api.dto.response.CourseLessonStyleResponse;
import com.cinx.learning.catalog.application.command.SaveLessonStyleCommand;
import com.cinx.learning.catalog.application.query.CourseLessonStyleView;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring")
public interface LessonStyleApiMapper {
    SaveLessonStyleCommand toCommand(SaveLessonStyleRequest request);

    CourseLessonStyleResponse toResponse(CourseLessonStyleView view);
}
