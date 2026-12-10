package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.AiLessonBuild;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;

@Mapper(componentModel = "spring", injectionStrategy = InjectionStrategy.CONSTRUCTOR)
interface AiLessonBuildPersistenceMapper {
    AiLessonBuild toDomain(AiLessonBuildJpaEntity entity);

    AiLessonBuildJpaEntity toEntity(AiLessonBuild domain);

    // the key, the lock version and the audit stamps belong to the stored row
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    @Mapping(target = "createdBy", ignore = true)
    @Mapping(target = "updatedBy", ignore = true)
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "version", ignore = true)
    void update(@MappingTarget AiLessonBuildJpaEntity entity, AiLessonBuild domain);
}
