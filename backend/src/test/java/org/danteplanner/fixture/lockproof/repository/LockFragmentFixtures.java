package org.danteplanner.fixture.lockproof.repository;

import jakarta.persistence.EntityManager;

import org.springframework.jdbc.core.JdbcOperations;

import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;

import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.planner.repository.PlannerLocks;
import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.UserRole;

public final class LockFragmentFixtures {

    private LockFragmentFixtures() {
    }

    public static final class UnguardedLocksImpl implements PlannerLocks {

        private final EntityManager entityManager;

        UnguardedLocksImpl(EntityManager entityManager) {
            this.entityManager = entityManager;
        }

        @Override
        public LockedPlanner lock(UUID plannerId) {
            entityManager.createNativeQuery("SELECT 1").setParameter("plannerId", plannerId).getSingleResult();
            return null;
        }
    }

    public static final class GuardedLocksImpl implements PlannerLocks {

        private final EntityManager entityManager;

        GuardedLocksImpl(EntityManager entityManager) {
            this.entityManager = entityManager;
        }

        @Override
        public LockedPlanner lock(UUID plannerId) {
            return LockOrder.acquire(new LockRequest.Planner(plannerId), witness -> statement(plannerId));
        }

        private LockedPlanner statement(UUID plannerId) {
            entityManager.createNativeQuery("SELECT 1").setParameter("plannerId", plannerId).getSingleResult();
            return null;
        }
    }

    public static final class JdbcLocksImpl implements AccountLocks {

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

    public static final class NoStatementLocksImpl implements AccountLocks {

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

    public static final class ReferencedEntryLocksImpl implements AccountLocks {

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
