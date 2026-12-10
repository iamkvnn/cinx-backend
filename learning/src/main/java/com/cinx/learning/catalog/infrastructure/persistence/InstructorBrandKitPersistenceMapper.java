package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.InstructorBrandKit;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring", injectionStrategy = InjectionStrategy.CONSTRUCTOR)
interface InstructorBrandKitPersistenceMapper {
    InstructorBrandKit toDomain(InstructorBrandKitJpaEntity entity);

    InstructorBrandKitJpaEntity toEntity(InstructorBrandKit domain);
}
