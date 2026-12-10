package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.application.AiVideoMinuteLedger;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Component
@RequiredArgsConstructor
class AiVideoMinuteLedgerAdapter implements AiVideoMinuteLedger {
    private static final String RESERVED = "RESERVED";

    private final AiVideoMinuteUsageJpaRepository usageRepository;
    private final AiVideoMinuteHoldJpaRepository holdRepository;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean reserve(String userId, String periodKey, String buildId, long minutes, long limit, LocalDateTime now) {
        if (holdRepository.existsById(buildId)) {
            return true;
        }
        AiVideoMinuteUsageJpaEntity usage = usageRepository.lock(userId, periodKey).orElseGet(() -> usageRepository.saveAndFlush(
                AiVideoMinuteUsageJpaEntity.builder().userId(userId).periodKey(periodKey).updatedAt(now).build()));
        if (limit != Long.MAX_VALUE && usage.getUsedMinutes() + usage.getReservedMinutes() + minutes > limit) {
            return false;
        }
        usage.setReservedMinutes(usage.getReservedMinutes() + minutes);
        usage.setUpdatedAt(now);
        holdRepository.save(AiVideoMinuteHoldJpaEntity.builder().buildId(buildId).userId(userId).periodKey(periodKey)
                .minutes(minutes).status(RESERVED).createdAt(now).build());
        return true;
    }

    @Override
    @Transactional
    public void settle(String buildId, Long chargedMinutes, LocalDateTime now) {
        close(buildId, chargedMinutes == null ? null : Math.max(0, chargedMinutes), "SETTLED", now);
    }

    @Override
    @Transactional
    public void release(String buildId, LocalDateTime now) {
        close(buildId, 0L, "RELEASED", now);
    }

    @Override
    @Transactional(readOnly = true)
    public long committed(String userId, String periodKey) {
        return usageRepository.findById(new AiVideoMinuteUsageJpaEntity.Key(userId, periodKey))
                .map(usage -> usage.getUsedMinutes() + usage.getReservedMinutes()).orElse(0L);
    }

    private void close(String buildId, Long chargedOrHeld, String status, LocalDateTime now) {
        holdRepository.lock(buildId).filter(hold -> RESERVED.equals(hold.getStatus())).ifPresent(hold -> {
            // a build is never charged above what it held
            long charged = chargedOrHeld == null ? hold.getMinutes() : Math.min(chargedOrHeld, hold.getMinutes());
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
