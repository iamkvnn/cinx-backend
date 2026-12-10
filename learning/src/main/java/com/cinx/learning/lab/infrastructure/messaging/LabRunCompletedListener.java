package com.cinx.learning.lab.infrastructure.messaging;

import com.cinx.learning.lab.application.ILabAttemptService;
import com.cinx.learning.lab.domain.LabCaseStatus;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabTestStatus;
import com.cinx.learning.lab.infrastructure.messaging.event.LabRunCompletedEvent;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessage;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessageRepository;
import com.cinx.common.messaging.InboxGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/** {@code LabRunCompleted} v1: the inbox row and everything the result changes commit together; a duplicate is a no-op. */
@Component
@RequiredArgsConstructor
class LabRunCompletedListener {
    static final String QUEUE = "learning.lab-run.queue";

    private final InboxMessageRepository inboxRepository;
    private final ILabAttemptService attempts;
    private final Clock clock;

    @RabbitListener(queues = QUEUE, containerFactory = "rabbitListenerContainerFactory")
    @Transactional
    public void consume(@Payload LabRunCompletedEvent event,
                        @Header(name = "eventId", required = false) String eventId,
                        @Header(name = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        String id = eventId != null && !eventId.isBlank() ? eventId : messageId;
        if (id == null || id.isBlank() || event.attemptId() == null || event.attemptId().isBlank()) {
            // nothing to deduplicate or to attach the result to: straight to the dead-letter queue
            throw new AmqpRejectAndDontRequeueException("lab run result without eventId or attemptId");
        }
        LabRunResult result;
        try {
            result = toResult(event);
        } catch (IllegalArgumentException | NullPointerException malformed) {
            throw new AmqpRejectAndDontRequeueException("malformed lab run result for attempt " + event.attemptId(), malformed);
        }
        if (!InboxGuard.claim(() -> inboxRepository.saveAndFlush(InboxMessage.builder().eventId(id).processedAt(LocalDateTime.now(clock)).build()))) {
            return;
        }
        attempts.complete(event.attemptId(), result);
    }

    static LabRunResult toResult(LabRunCompletedEvent event) {
        List<LabRunResult.Case> cases = event.cases() == null ? List.of() : event.cases().stream()
                .map(c -> new LabRunResult.Case(c.caseId(), LabCaseStatus.valueOf(c.status()), c.timeMs(), c.memoryKb(), c.stdout(), c.stderr()))
                .toList();
        List<LabRunResult.Test> tests = event.tests() == null ? List.of() : event.tests().stream()
                .map(t -> new LabRunResult.Test(t.testId(), t.file(), t.name(), LabTestStatus.valueOf(t.status()), t.timeMs(), t.message()))
                .toList();
        List<LabRunResult.Step> steps = event.steps() == null ? List.of() : event.steps().stream()
                .map(s -> new LabRunResult.Step(s.stepId(), s.passed(), s.message(), s.timeMs())).toList();
        LabCheck.Environment check = event.environmentCheck() == null ? null : new LabCheck.Environment(event.environmentCheck().setupOk(),
                event.environmentCheck().setupLog(), event.environmentCheck().setupMs(),
                event.environmentCheck().steps() == null ? List.of() : event.environmentCheck().steps().stream()
                        .map(s -> new LabCheck.EnvironmentStep(s.stepId(), s.before(), s.beforeMessage(), s.solveOk(), s.solveLog(), s.after(),
                                s.afterMessage())).toList());
        return new LabRunResult(LabRunOutcome.valueOf(event.outcome()), event.compileOutput(), event.customOutput(), cases,
                event.startedAt(), event.finishedAt(), tests, event.buildLog(), steps, check);
    }
}
