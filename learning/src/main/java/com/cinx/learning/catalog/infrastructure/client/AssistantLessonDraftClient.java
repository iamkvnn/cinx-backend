package com.cinx.learning.catalog.infrastructure.client;

import com.cinx.learning.config.AssistantFeignConfig;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

import java.util.List;

/** The assistant is not in Eureka: it is reached at a configured address, with its own service-token audience. */
@FeignClient(name = "assistant-lesson-drafts", url = "${cinx.assistant.internal-base-url:http://assistant:8092}",
        path = "/internal/lesson-drafts", configuration = AssistantFeignConfig.class)
interface AssistantLessonDraftClient {
    @GetMapping("/{draftId}")
    Draft get(@PathVariable("draftId") String draftId);

    record Draft(String id, String courseId, String lessonId, String lessonType, String language, String voice,
                 Integer version, List<JsonNode> scenes, JsonNode layoutSet) {
    }
}
