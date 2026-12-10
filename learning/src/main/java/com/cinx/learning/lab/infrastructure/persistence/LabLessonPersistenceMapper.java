package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabHint;
import com.cinx.learning.lab.domain.LabLanguage;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabProjectFile;
import com.cinx.learning.lab.domain.LabStep;
import com.cinx.learning.lab.domain.LabTestCase;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;
import org.mapstruct.Named;

import java.util.List;

@Mapper(componentModel = "spring", injectionStrategy = InjectionStrategy.CONSTRUCTOR)
interface LabLessonPersistenceMapper {
    LabLesson toDomain(LabLessonJpaEntity entity);

    LabLessonJpaEntity toEntity(LabLesson domain);

    // the key, the lock version and the stamps belong to the stored row; the child lists are replaced in place
    @Mapping(target = "lessonId", ignore = true)
    @Mapping(target = "courseId", ignore = true)
    @Mapping(target = "version", ignore = true)
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    void update(@MappingTarget LabLessonJpaEntity entity, LabLesson domain);

    LabLanguage toDomain(LabLanguageRow row);

    LabLanguageRow toRow(LabLanguage language);

    LabTestCase toDomain(LabTestCaseRow row);

    LabTestCaseRow toRow(LabTestCase testCase);

    LabProjectFile toDomain(LabProjectFileRow row);

    LabProjectFileRow toRow(LabProjectFile file);

    @Mapping(target = "hints", source = "hints", qualifiedByName = "hintsFromJson")
    LabStep toDomain(LabStepRow row);

    @Mapping(target = "hints", source = "hints", qualifiedByName = "hintsToJson")
    LabStepRow toRow(LabStep step);

    @Named("hintsFromJson")
    default List<String> hintsFromJson(String json) {
        return LabStepHintsConverter.read(json);
    }

    @Named("hintsToJson")
    default String hintsToJson(List<String> hints) {
        return LabStepHintsConverter.write(hints);
    }

    LabHint toDomain(LabHintRow row);

    LabHintRow toRow(LabHint hint);
}
