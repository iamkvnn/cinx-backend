package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabSessionGate;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Locks the one gate row with SELECT ... FOR UPDATE; the lock lasts until the caller's transaction ends. */
@Component
class LabSessionGateAdapter implements LabSessionGate {
    private static final byte ROW = 1;

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lock() {
        if (entityManager.find(LabSessionGateJpaEntity.class, ROW, LockModeType.PESSIMISTIC_WRITE) == null) {
            throw new IllegalStateException("The lab session gate row is missing");
        }
    }
}
