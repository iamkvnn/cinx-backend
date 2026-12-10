package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.InstructorVoice;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring", injectionStrategy = InjectionStrategy.CONSTRUCTOR)
interface InstructorVoicePersistenceMapper {
    InstructorVoice toDomain(InstructorVoiceJpaEntity entity);

    InstructorVoiceJpaEntity toEntity(InstructorVoice domain);
}
