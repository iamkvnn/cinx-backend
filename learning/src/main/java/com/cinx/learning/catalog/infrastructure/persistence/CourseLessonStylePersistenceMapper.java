package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.CourseLessonStyle;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring", injectionStrategy = InjectionStrategy.CONSTRUCTOR)
interface CourseLessonStylePersistenceMapper {
    CourseLessonStyle toDomain(CourseLessonStyleJpaEntity entity);

    CourseLessonStyleJpaEntity toEntity(CourseLessonStyle domain);
}
