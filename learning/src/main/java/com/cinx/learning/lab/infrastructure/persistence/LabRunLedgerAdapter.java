package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.application.LabRunLedger;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Component
@RequiredArgsConstructor
class LabRunLedgerAdapter implements LabRunLedger {
    private static final String RESERVED = "RESERVED";

    private final LabRunUsageJpaRepository usageRepository;
    private final LabRunHoldJpaRepository holdRepository;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean reserve(String userId, String periodKey, String attemptId, long limit, LocalDateTime now) {
        if (holdRepository.existsById(attemptId)) {
            return true;
        }
        LabRunUsageJpaEntity usage = usageRepository.lock(userId, periodKey).orElseGet(() -> usageRepository.saveAndFlush(
                LabRunUsageJpaEntity.builder().userId(userId).periodKey(periodKey).updatedAt(now).build()));
        if (limit != Long.MAX_VALUE && usage.getUsedRuns() + usage.getReservedRuns() + 1 > limit) {
            return false;
        }
        usage.setReservedRuns(usage.getReservedRuns() + 1);
        usage.setUpdatedAt(now);
        holdRepository.save(LabRunHoldJpaEntity.builder().attemptId(attemptId).userId(userId).periodKey(periodKey)
                .runs(1).status(RESERVED).createdAt(now).build());
        return true;
    }

    @Override
    @Transactional
    public void settle(String attemptId, LocalDateTime now) {
        close(attemptId, true, now);
    }

    @Override
    @Transactional
    public void release(String attemptId, LocalDateTime now) {
        close(attemptId, false, now);
    }

    @Override
    @Transactional(readOnly = true)
    public long spent(String userId, String periodKey) {
        return usageRepository.findById(new LabRunUsageJpaEntity.Key(userId, periodKey))
                .map(u -> u.getUsedRuns() + u.getReservedRuns()).orElse(0L);
    }

    private void close(String attemptId, boolean charge, LocalDateTime now) {
        holdRepository.lock(attemptId).filter(hold -> RESERVED.equals(hold.getStatus())).ifPresent(hold -> {
            usageRepository.lock(hold.getUserId(), hold.getPeriodKey()).ifPresent(usage -> {
                usage.setReservedRuns(Math.max(0, usage.getReservedRuns() - hold.getRuns()));
                usage.setUsedRuns(usage.getUsedRuns() + (charge ? hold.getRuns() : 0));
                usage.setUpdatedAt(now);
            });
            hold.setStatus(charge ? "SETTLED" : "RELEASED");
            hold.setSettledAt(now);
        });
    }
}
