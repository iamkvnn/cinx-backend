package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.application.LabMinuteLedger;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Component
@RequiredArgsConstructor
class LabMinuteLedgerAdapter implements LabMinuteLedger {
    private static final String RESERVED = "RESERVED";

    private final LabMinuteUsageJpaRepository usageRepository;
    private final LabMinuteHoldJpaRepository holdRepository;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean reserve(String userId, String periodKey, String sessionId, long minutes, long limit, LocalDateTime now) {
        if (holdRepository.existsById(sessionId)) {
            return true;
        }
        LabMinuteUsageJpaEntity usage = usageRepository.lock(userId, periodKey).orElseGet(() -> usageRepository.saveAndFlush(
                LabMinuteUsageJpaEntity.builder().userId(userId).periodKey(periodKey).updatedAt(now).build()));
        if (limit != Long.MAX_VALUE && usage.getUsedMinutes() + usage.getReservedMinutes() + minutes > limit) {
            return false;
        }
        usage.setReservedMinutes(usage.getReservedMinutes() + minutes);
        usage.setUpdatedAt(now);
        holdRepository.save(LabMinuteHoldJpaEntity.builder().sessionId(sessionId).userId(userId).periodKey(periodKey)
                .minutes(minutes).status(RESERVED).createdAt(now).build());
        return true;
    }

    @Override
    @Transactional
    public void settle(String sessionId, long chargedMinutes, LocalDateTime now) {
        close(sessionId, Math.max(0, chargedMinutes), "SETTLED", now);
    }

    @Override
    @Transactional
    public void release(String sessionId, LocalDateTime now) {
        close(sessionId, 0, "RELEASED", now);
    }

    @Override
    @Transactional(readOnly = true)
    public long spent(String userId, String periodKey) {
        return usageRepository.findById(new LabMinuteUsageJpaEntity.Key(userId, periodKey))
                .map(u -> u.getUsedMinutes() + u.getReservedMinutes()).orElse(0L);
    }

    private void close(String sessionId, long charged, String status, LocalDateTime now) {
        holdRepository.lock(sessionId).filter(hold -> RESERVED.equals(hold.getStatus())).ifPresent(hold -> {
            usageRepository.lock(hold.getUserId(), hold.getPeriodKey()).ifPresent(usage -> {
                usage.setReservedMinutes(Math.max(0, usage.getReservedMinutes() - hold.getMinutes()));
                usage.setUsedMinutes(usage.getUsedMinutes() + charged);
                usage.setUpdatedAt(now);
            });
            hold.setStatus(status);
            hold.setChargedMinutes(charged);
            hold.setSettledAt(now);
        });
    }
}
