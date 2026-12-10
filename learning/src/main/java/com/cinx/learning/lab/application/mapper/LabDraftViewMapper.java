package com.cinx.learning.lab.application.mapper;

import com.cinx.learning.lab.application.query.LabDraftView;
import com.cinx.learning.lab.application.query.LabRuntimeView;
import com.cinx.learning.lab.domain.LabHint;
import com.cinx.learning.lab.domain.LabLanguage;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabRuntime;
import com.cinx.learning.lab.domain.LabTestCase;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface LabDraftViewMapper {
    @Mapping(target = "grading", source = "gradingMode")
    @Mapping(target = "cases", source = "testCases")
    @Mapping(target = "contentHash", source = "draftHash")
    LabDraftView toView(LabLesson lab);

    LabDraftView.Language toView(LabLanguage language);

    LabDraftView.TestCase toView(LabTestCase testCase);

    default String toView(LabHint hint) {
        return hint.getBody();
    }

    @Mapping(target = "functionMode", expression = "java(runtime.supportsFunctionMode())")
    LabRuntimeView toView(LabRuntime runtime);
}
