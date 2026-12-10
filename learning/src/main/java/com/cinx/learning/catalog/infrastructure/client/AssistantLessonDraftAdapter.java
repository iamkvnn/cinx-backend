package com.cinx.learning.catalog.infrastructure.client;

import com.cinx.learning.catalog.application.LessonDraftSource;
import com.cinx.learning.shared.application.UpstreamCallException;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class AssistantLessonDraftAdapter implements LessonDraftSource {
    private final AssistantLessonDraftClient client;

    @Override
    public Optional<Snapshot> find(String draftId) {
        try {
            AssistantLessonDraftClient.Draft draft = client.get(draftId);
            if (draft == null || draft.id() == null || draft.version() == null) {
                return Optional.empty();
            }
            return Optional.of(new Snapshot(draft.id(), draft.courseId(), draft.lessonId(), draft.lessonType(),
                    draft.language(), draft.voice(), draft.version(), draft.scenes() == null ? List.of() : draft.scenes(), draft.layoutSet()));
        } catch (FeignException.NotFound notFound) {
            return Optional.empty();
        } catch (FeignException e) {
            throw new UpstreamCallException(false, e);
        }
    }
}
