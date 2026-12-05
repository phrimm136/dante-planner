package org.danteplanner.fixture.lockproof.repository;

import jakarta.persistence.EntityManager;

import org.springframework.jdbc.core.JdbcOperations;

import java.time.Instant;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;

import org.danteplanner.backend.planner.repository.LockedPlanners;
import org.danteplanner.backend.planner.repository.PlannerLockOutcome;
import org.danteplanner.backend.planner.repository.PlannerLocks;
import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.AnyLifeOutcome;
import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.HoldOutcome;
import org.danteplanner.backend.user.api.OwnOutcome;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableAccount;
import org.danteplanner.backend.user.api.PurgeableOutcome;
import org.danteplanner.backend.user.api.UserRole;

public final class LockFragmentFixtures {

    private LockFragmentFixtures() {
    }

    abstract static class OnlyLockPlannerLocks implements PlannerLocks {

        @Override
        public PlannerLockOutcome lockClaimed(OwnedAccount owner, UUID plannerId) {
            throw new UnsupportedOperationException("the fixture locks one planner");
        }

        @Override
        public LockedPlanners<OwnedAccount> lockAllOwnedBy(OwnedAccount owner) {
            throw new UnsupportedOperationException("the fixture locks one planner");
        }

        @Override
        public LockedPlanners<DeactivatedAccount> lockAllOwnedBy(DeactivatedAccount owner) {
            throw new UnsupportedOperationException("the fixture locks one planner");
        }

        @Override
        public LockedPlanners<PurgeableAccount> lockAllOwnedBy(PurgeableAccount owner) {
            throw new UnsupportedOperationException("the fixture locks one planner");
        }
    }

    abstract static class ActiveOnlyAccountLocks implements AccountLocks {

        @Override
        public HeldAccount holdNamed(long userId) {
            throw new UnsupportedOperationException("the fixture holds through hold");
        }

        @Override
        public HoldOutcome holdIfActive(long userId) {
            throw new UnsupportedOperationException("the fixture holds through hold");
        }

        @Override
        public OwnedAccount ownNamed(long userId) {
            throw new UnsupportedOperationException("the fixture owns through own");
        }

        @Override
        public OwnOutcome ownIfActive(long userId) {
            throw new UnsupportedOperationException("the fixture owns through own");
        }

        @Override
        public AnyLifeOutcome ownAnyLife(long userId) {
            throw new UnsupportedOperationException("the fixture owns through own");
        }

        @Override
        public PurgeableOutcome ownPurgeable(long userId, Instant cutoff) {
            throw new UnsupportedOperationException("the fixture owns through own");
        }
    }

    public static final class UnguardedLocksImpl extends OnlyLockPlannerLocks {

        private final EntityManager entityManager;

        UnguardedLocksImpl(EntityManager entityManager) {
            this.entityManager = entityManager;
        }

        @Override
        public PlannerLockOutcome lock(UUID plannerId) {
            entityManager.createNativeQuery("SELECT 1").setParameter("plannerId", plannerId).getSingleResult();
            return null;
        }
    }

    public static final class GuardedLocksImpl extends OnlyLockPlannerLocks {

        private final EntityManager entityManager;

        GuardedLocksImpl(EntityManager entityManager) {
            this.entityManager = entityManager;
        }

        @Override
        public PlannerLockOutcome lock(UUID plannerId) {
            return LockOrder.acquire(new LockRequest.Planner(plannerId), witness -> statement(plannerId));
        }

        private PlannerLockOutcome statement(UUID plannerId) {
            entityManager.createNativeQuery("SELECT 1").setParameter("plannerId", plannerId).getSingleResult();
            return null;
        }
    }

    public static final class JdbcLocksImpl extends ActiveOnlyAccountLocks {

        private final JdbcOperations jdbc;

        JdbcLocksImpl(JdbcOperations jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public HeldAccount hold(long userId) {
            return LockOrder.acquire(new LockRequest.Account(userId, Mode.SHARED), witness -> {
                jdbc.queryForList("SELECT id FROM users WHERE id = ? FOR SHARE", userId);
                return HeldAccount.of(witness, userId, UserRole.NORMAL, null, null);
            });
        }

        @Override
        public OwnedAccount own(long userId) {
            return LockOrder.acquire(new LockRequest.Account(userId, Mode.EXCLUSIVE), witness -> {
                jdbc.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE", userId);
                return OwnedAccount.of(witness, userId, UserRole.NORMAL, null, null);
            });
        }
    }

    public static final class NoStatementLocksImpl extends ActiveOnlyAccountLocks {

        @Override
        public HeldAccount hold(long userId) {
            return LockOrder.acquire(new LockRequest.Account(userId, Mode.SHARED),
                    witness -> HeldAccount.of(witness, userId, UserRole.ADMIN, null, null));
        }

        @Override
        public OwnedAccount own(long userId) {
            return LockOrder.acquire(new LockRequest.Account(userId, Mode.EXCLUSIVE),
                    witness -> OwnedAccount.of(witness, userId, UserRole.ADMIN, null, null));
        }
    }

    public static final class ReferencedEntryLocksImpl extends ActiveOnlyAccountLocks {

        @Override
        public HeldAccount hold(long userId) {
            BiFunction<LockRequest, Function<Witness, HeldAccount>, HeldAccount> enter = LockOrder::acquire;
            return enter.apply(new LockRequest.Account(userId, Mode.SHARED),
                    witness -> HeldAccount.of(witness, userId, UserRole.ADMIN, null, null));
        }

        @Override
        public OwnedAccount own(long userId) {
            throw new UnsupportedOperationException("the fixture enters the order only through hold");
        }
    }
}
