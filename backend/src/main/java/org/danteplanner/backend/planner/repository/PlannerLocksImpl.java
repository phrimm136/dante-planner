package org.danteplanner.backend.planner.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import java.util.UUID;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;
import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableAccount;

class PlannerLocksImpl implements PlannerLocks {

    private static final String LOCK_CONTENT =
            "SELECT 1 FROM planner_content WHERE planner_id = :plannerId FOR UPDATE";

    private static final String LOCK_CLAIMED =
            "SELECT 1 FROM planner WHERE id = :plannerId AND user_id = :userId FOR UPDATE";

    private static final String LOCK_CONTENT_OWNED_BY = "SELECT BIN_TO_UUID(c.planner_id) FROM planner p"
            + " JOIN planner_content c ON c.planner_id = p.id WHERE p.user_id = :userId ORDER BY p.id FOR UPDATE OF c";

    private final EntityManager entityManager;

    PlannerLocksImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public PlannerLockOutcome lock(UUID plannerId) {
        return LockOrder.acquire(new LockRequest.Planner(plannerId), witness -> lockedIfFound(witness, plannerId,
                entityManager.createNativeQuery(LOCK_CONTENT).setParameter("plannerId", plannerId)));
    }

    @Override
    public PlannerLockOutcome lockClaimed(OwnedAccount owner, UUID plannerId) {
        return LockOrder.acquire(new LockRequest.Planner(plannerId), witness -> lockedIfFound(witness, plannerId,
                entityManager.createNativeQuery(LOCK_CLAIMED)
                        .setParameter("plannerId", plannerId)
                        .setParameter("userId", owner.userId())));
    }

    private static PlannerLockOutcome lockedIfFound(Witness witness, UUID plannerId, Query statement) {
        return switch (Option.from(statement.getResultList().stream().findFirst())) {
            case Option.Some<?> locked -> new PlannerLockOutcome.Locked(LockedPlanner.of(witness, plannerId));
            case Option.None<?> absent -> new PlannerLockOutcome.Absent();
        };
    }

    @Override
    public LockedPlanners<OwnedAccount> lockAllOwnedBy(OwnedAccount owner) {
        return lockContentOwnedBy(owner.userId());
    }

    @Override
    public LockedPlanners<DeactivatedAccount> lockAllOwnedBy(DeactivatedAccount owner) {
        return lockContentOwnedBy(owner.userId());
    }

    @Override
    public LockedPlanners<PurgeableAccount> lockAllOwnedBy(PurgeableAccount owner) {
        return lockContentOwnedBy(owner.userId());
    }

    private <L> LockedPlanners<L> lockContentOwnedBy(long userId) {
        return LockOrder.acquire(new LockRequest.PlannersOf(userId), witness -> LockedPlanners.of(witness, userId,
                entityManager.createNativeQuery(LOCK_CONTENT_OWNED_BY)
                        .setParameter("userId", userId)
                        .getResultList()
                        .stream()
                        .map(id -> UUID.fromString((String) id))
                        .toList()));
    }
}
