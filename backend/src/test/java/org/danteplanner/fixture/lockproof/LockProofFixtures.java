package org.danteplanner.fixture.lockproof;

import jakarta.persistence.EntityManager;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.UserRole;

public final class LockProofFixtures {

    private LockProofFixtures() {
    }

    public static final class ForgedProof {

        HeldAccount forged() {
            return HeldAccount.of(1L, UserRole.NORMAL, null, null);
        }
    }

    public static final class ReferencedFactory {

        interface Factory {
            HeldAccount make(long userId, UserRole role, Instant bannedAt, Instant timeoutUntil);
        }

        Factory factory() {
            return HeldAccount::of;
        }
    }

    public static final class KeptProof {

        private final HeldAccount kept;

        KeptProof(HeldAccount kept) {
            this.kept = kept;
        }

        long userId() {
            return kept.userId();
        }
    }

    public static final class KeptOptionalProof {

        private final Option<HeldAccount> kept;

        KeptOptionalProof(Option<HeldAccount> kept) {
            this.kept = kept;
        }

        Option<HeldAccount> kept() {
            return kept;
        }
    }

    public static final class KeptProofArray {

        private final HeldAccount[] kept;

        KeptProofArray(HeldAccount[] kept) {
            this.kept = kept.clone();
        }

        int count() {
            return kept.length;
        }
    }

    @RestController
    public static final class ProofController {

        public long handle(HeldAccount account) {
            return account.userId();
        }
    }

    @RestController
    public static final class OptionalProofController {

        public Option<HeldAccount> handle(long userId) {
            return new Option.None<>();
        }
    }

    public static class TransactionalProofReturner {

        @Transactional
        public HeldAccount held(HeldAccount account) {
            return account;
        }
    }

    public static class TransactionalOptionalProofReturner {

        @Transactional
        public Option<HeldAccount> held(HeldAccount account) {
            return new Option.Some<>(account);
        }
    }

    public static class PackagePrivateTransactionalProofReturner {

        @Transactional
        HeldAccount held(HeldAccount account) {
            return account;
        }
    }

    public static final class UnguardedLocksImpl {

        private final EntityManager entityManager;

        UnguardedLocksImpl(EntityManager entityManager) {
            this.entityManager = entityManager;
        }

        public Object lock(UUID plannerId) {
            return entityManager.createNativeQuery("SELECT 1").setParameter("plannerId", plannerId).getSingleResult();
        }
    }

    public static final class GuardedLocksImpl {

        private final EntityManager entityManager;

        GuardedLocksImpl(EntityManager entityManager) {
            this.entityManager = entityManager;
        }

        public Object lock(UUID plannerId) {
            return LockOrder.acquire(new LockRequest.Planner(plannerId), () -> statement(plannerId));
        }

        private Object statement(UUID plannerId) {
            return entityManager.createNativeQuery("SELECT 1").setParameter("plannerId", plannerId).getSingleResult();
        }
    }
}
