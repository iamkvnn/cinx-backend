package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.InstructorBrandTemplate;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring", injectionStrategy = InjectionStrategy.CONSTRUCTOR)
interface InstructorBrandTemplatePersistenceMapper {
    InstructorBrandTemplate toDomain(InstructorBrandTemplateJpaEntity entity);

    InstructorBrandTemplateJpaEntity toEntity(InstructorBrandTemplate domain);
}
