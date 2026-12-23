package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.command.AttachAiLessonBuildCommand;
import com.cinx.learning.catalog.domain.AiBuildStatus;
import com.cinx.learning.catalog.domain.AiLessonBuild;
import com.cinx.learning.catalog.domain.AiLessonBuildRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Attaches a video its author asked to have attached, once the render result is committed, so that a refused attach
 * never undoes the finished build. A refusal clears the request: the build stays READY for the author to attach.
 */
@Slf4j
@Component
class AiBuildAutoAttach {
    private final AiLessonBuildRepository builds;
    private final IAiLessonBuildService service;
    private final TransactionTemplate transaction;

    AiBuildAutoAttach(AiLessonBuildRepository builds, IAiLessonBuildService service, PlatformTransactionManager manager) {
        this.builds = builds;
        this.service = service;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener
    public void onRendered(AiBuildRenderedEvent event) {
        AiLessonBuild build = builds.findById(event.buildId()).orElse(null);
        if (build == null || !build.isAttachWhenReady() || build.getStatus() != AiBuildStatus.READY) {
            return;
        }
        try {
            transaction.executeWithoutResult(status -> service.attach(build.getCreatedBy(), build.getCourseId(),
                    build.getLessonId(), build.getId(), new AttachAiLessonBuildCommand(null, true)));
        } catch (RuntimeException e) {
            log.warn("The finished video was not attached buildId={}: {}", build.getId(), e.getMessage());
            transaction.executeWithoutResult(status -> builds.findById(build.getId()).ifPresent(found -> {
                found.setAttachWhenReady(false);
                builds.save(found);
            }));
        }
    }
}
