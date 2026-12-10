package com.cinx.learning.lab.api.kind;

import org.springframework.context.annotation.Import;

/**
 * The real per-kind APIs for a controller slice test. The test mocks the services they need: the three attempt
 * services, the three authoring services, the release service and the mapper.
 */
@Import({LabKindApis.class, CodeLabApi.class, ProjectLabApi.class, EnvironmentLabApi.class})
public class LabKindTestBeans {
}
