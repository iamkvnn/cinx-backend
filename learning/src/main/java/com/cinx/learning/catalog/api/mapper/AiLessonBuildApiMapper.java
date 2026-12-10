package com.cinx.learning.catalog.api.mapper;

import com.cinx.learning.catalog.api.dto.request.AttachAiLessonBuildRequest;
import com.cinx.learning.catalog.api.dto.request.StartAiLessonBuildRequest;
import com.cinx.learning.catalog.api.dto.response.AiLessonBuildResponse;
import com.cinx.learning.catalog.api.dto.response.AiLessonBuildsResponse;
import com.cinx.learning.catalog.application.command.AttachAiLessonBuildCommand;
import com.cinx.learning.catalog.application.command.StartAiLessonBuildCommand;
import com.cinx.learning.catalog.application.query.AiLessonBuildView;
import com.cinx.learning.catalog.application.query.AiLessonBuildsView;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring")
public interface AiLessonBuildApiMapper {
    StartAiLessonBuildCommand toCommand(StartAiLessonBuildRequest request);

    default AttachAiLessonBuildCommand toCommand(AttachAiLessonBuildRequest request) {
        return request == null ? new AttachAiLessonBuildCommand(null, false)
                : new AttachAiLessonBuildCommand(request.targetLessonId(), Boolean.TRUE.equals(request.replace()));
    }

    AiLessonBuildResponse toResponse(AiLessonBuildView view);

    AiLessonBuildsResponse toResponse(AiLessonBuildsView view);
}
