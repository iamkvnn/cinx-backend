package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.application.SubtitleMinuteLedger;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Component
@RequiredArgsConstructor
class SubtitleMinuteLedgerAdapter implements SubtitleMinuteLedger {
    private static final String RESERVED = "RESERVED";

    private final SubtitleMinuteUsageJpaRepository usageRepository;
    private final SubtitleMinuteHoldJpaRepository holdRepository;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean reserve(String userId, String periodKey, String jobId, long minutes, long limit, LocalDateTime now) {
        if (holdRepository.existsById(jobId)) {
            return true;
        }
        SubtitleMinuteUsageJpaEntity usage = usageRepository.lock(userId, periodKey).orElseGet(() -> usageRepository.saveAndFlush(
                SubtitleMinuteUsageJpaEntity.builder().userId(userId).periodKey(periodKey).updatedAt(now).build()));
        if (limit != Long.MAX_VALUE && usage.getUsedMinutes() + usage.getReservedMinutes() + minutes > limit) {
            return false;
        }
        usage.setReservedMinutes(usage.getReservedMinutes() + minutes);
        usage.setUpdatedAt(now);
        holdRepository.save(SubtitleMinuteHoldJpaEntity.builder().jobId(jobId).userId(userId).periodKey(periodKey)
                .minutes(minutes).status(RESERVED).createdAt(now).build());
        return true;
    }

    @Override
    @Transactional
    public void settle(String jobId, Long chargedMinutes, LocalDateTime now) {
        close(jobId, chargedMinutes == null ? null : Math.max(0, chargedMinutes), "SETTLED", now);
    }

    @Override
    @Transactional
    public void release(String jobId, LocalDateTime now) {
        close(jobId, 0L, "RELEASED", now);
    }

    private void close(String jobId, Long chargedOrHeld, String status, LocalDateTime now) {
        holdRepository.lock(jobId).filter(hold -> RESERVED.equals(hold.getStatus())).ifPresent(hold -> {
            long charged = chargedOrHeld == null ? hold.getMinutes() : chargedOrHeld;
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
