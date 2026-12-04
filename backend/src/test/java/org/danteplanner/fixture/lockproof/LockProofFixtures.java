package org.danteplanner.fixture.lockproof;

import jakarta.persistence.EntityManager;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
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

    public static final class ForgedLocksImpl {

        static HeldAccount assume(long userId) {
            return HeldAccount.of(userId, UserRole.ADMIN, null, null);
        }
    }

    public static final class TrustedLocks implements AccountLocks {

        @Override
        public HeldAccount hold(long userId) {
            return HeldAccount.of(userId, UserRole.ADMIN, null, null);
        }

        @Override
        public OwnedAccount own(long userId) {
            return OwnedAccount.of(userId, UserRole.ADMIN, null, null);
        }
    }

    public static final class ServiceHoldingTheEntityManager {

        private final EntityManager entityManager;

        ServiceHoldingTheEntityManager(EntityManager entityManager) {
            this.entityManager = entityManager;
        }

        Object count() {
            return entityManager.createQuery("SELECT COUNT(u) FROM User u").getSingleResult();
        }
    }
}
