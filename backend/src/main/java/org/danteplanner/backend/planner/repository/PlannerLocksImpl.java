package org.danteplanner.backend.planner.repository;

import jakarta.persistence.EntityManager;

import java.util.UUID;

import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;

class PlannerLocksImpl implements PlannerLocks {

    private static final String LOCK_CONTENT =
            "SELECT COUNT(*) FROM planner_content WHERE planner_id = :plannerId FOR UPDATE";

    private final EntityManager entityManager;

    PlannerLocksImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public LockedPlanner lock(UUID plannerId) {
        return LockOrder.acquire(new LockRequest.Planner(plannerId), () -> {
            entityManager.createNativeQuery(LOCK_CONTENT).setParameter("plannerId", plannerId).getSingleResult();
            return LockedPlanner.of(plannerId);
        }, held -> LockedPlanner.of(plannerId));
    }
}
