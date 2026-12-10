package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabAttempt;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;

@Mapper(componentModel = "spring", injectionStrategy = InjectionStrategy.CONSTRUCTOR)
interface LabAttemptPersistenceMapper {
    LabAttempt toDomain(LabAttemptJpaEntity entity);

    LabAttemptJpaEntity toEntity(LabAttempt domain);

    // the key and the lock version belong to the stored row
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "version", ignore = true)
    void update(@MappingTarget LabAttemptJpaEntity entity, LabAttempt domain);
}
