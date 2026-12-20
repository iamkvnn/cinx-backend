package com.cinx.learning.catalog.application.mapper;

import com.cinx.common.mapper.BaseMapper;
import com.cinx.common.mapper.CreateMapper;
import com.cinx.common.mapper.UpdateMapper;
import com.cinx.learning.catalog.application.command.CreateVideoQuestionCommand;
import com.cinx.learning.catalog.application.command.UpdateVideoQuestionCommand;
import com.cinx.learning.catalog.application.query.VideoQuestionView;
import com.cinx.learning.catalog.domain.VideoQuestion;
import org.mapstruct.BeanMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;
import org.mapstruct.NullValuePropertyMappingStrategy;

@Mapper(componentModel = "spring")
public interface VideoQuestionMapper extends BaseMapper<VideoQuestion, VideoQuestionView>,
        CreateMapper<VideoQuestion, CreateVideoQuestionCommand>,
        UpdateMapper<VideoQuestion, UpdateVideoQuestionCommand> {

    @Override
    @BeanMapping(nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.IGNORE)
    @Mapping(target = "options", ignore = true)
    void partialUpdate(@MappingTarget VideoQuestion question, UpdateVideoQuestionCommand request);
}
