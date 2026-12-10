package com.cinx.auth.account.infrastructure.persistence;

import com.cinx.auth.account.domain.EmailCode;
import com.cinx.auth.account.domain.EmailCodePurpose;
import com.cinx.auth.account.domain.EmailCodeRepository;
import com.cinx.auth.shared.infrastructure.persistence.Times;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Component
@RequiredArgsConstructor
class EmailCodeRepositoryAdapter implements EmailCodeRepository {
    private final EmailCodeJpaRepository codes;

    @Override
    @Transactional
    public Optional<EmailCode> lock(String accountId, EmailCodePurpose purpose) {
        return codes.lock(accountId, purpose).map(entity -> new EmailCode(entity.getId(), entity.getAccountId(),
                entity.getPurpose(), entity.getCodeHash(), Times.instant(entity.getExpiresAt()), entity.getAttempts(),
                Times.instant(entity.getConsumedAt()), Times.instant(entity.getLastSentAt()),
                Times.instant(entity.getCreatedAt())));
    }

    @Override
    @Transactional
    public EmailCode save(EmailCode code) {
        EmailCodeJpaEntity entity = codes.findById(code.getId()).orElseGet(EmailCodeJpaEntity::new);
        entity.setId(code.getId());
        entity.setAccountId(code.getAccountId());
        entity.setPurpose(code.getPurpose());
        entity.setCodeHash(code.getCodeHash());
        entity.setExpiresAt(Times.local(code.getExpiresAt()));
        entity.setAttempts(code.getAttempts());
        entity.setConsumedAt(Times.local(code.getConsumedAt()));
        entity.setLastSentAt(Times.local(code.getLastSentAt()));
        entity.setCreatedAt(Times.local(code.getCreatedAt()));
        codes.save(entity);
        return code;
    }
}
