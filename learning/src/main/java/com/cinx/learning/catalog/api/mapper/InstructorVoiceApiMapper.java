package com.cinx.learning.catalog.api.mapper;

import com.cinx.learning.catalog.api.dto.request.SaveInstructorVoiceRequest;
import com.cinx.learning.catalog.api.dto.response.InstructorVoiceResponse;
import com.cinx.learning.catalog.api.dto.response.InstructorVoiceUploadResponse;
import com.cinx.learning.catalog.application.command.SaveInstructorVoiceCommand;
import com.cinx.learning.catalog.application.query.InstructorVoiceUploadView;
import com.cinx.learning.catalog.application.query.InstructorVoiceView;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring")
public interface InstructorVoiceApiMapper {
    SaveInstructorVoiceCommand toCommand(SaveInstructorVoiceRequest request);

    InstructorVoiceResponse toResponse(InstructorVoiceView view);

    InstructorVoiceUploadResponse toResponse(InstructorVoiceUploadView view);
}
