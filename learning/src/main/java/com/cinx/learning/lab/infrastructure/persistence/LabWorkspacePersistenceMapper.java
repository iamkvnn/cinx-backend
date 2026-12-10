package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabWorkspace;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring", injectionStrategy = InjectionStrategy.CONSTRUCTOR)
interface LabWorkspacePersistenceMapper {
    LabWorkspace toDomain(LabWorkspaceJpaEntity entity);

    LabWorkspaceJpaEntity toEntity(LabWorkspace domain);
}
