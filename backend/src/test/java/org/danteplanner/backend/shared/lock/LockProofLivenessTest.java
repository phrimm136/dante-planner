package org.danteplanner.backend.shared.lock;

import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.support.StubTransactionManager;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.UserRole;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LockProofLivenessTest {

    private static final long USER_ID = 5L;

    private static final String DEAD = "outside the transaction that took its lock";

    private final StubTransactionManager transactionManager = new StubTransactionManager();

    @Test
    void userId_WhenReadInsideItsTransaction_Answers() {
        long read = inTransaction(() -> held().userId());

        assertThat(read).isEqualTo(USER_ID);
    }

    @Test
    void userId_WhenReadAfterTheTransactionCommitted_Throws() {
        HeldAccount held = inTransaction(this::held);

        assertThatThrownBy(held::userId).isInstanceOf(IllegalStateException.class).hasMessageContaining(DEAD);
    }

    @Test
    void userId_WhenReadAfterTheTransactionRolledBack_Throws() {
        List<HeldAccount> kept = new ArrayList<>();

        assertThatThrownBy(() -> inTransaction(() -> {
            kept.add(held());
            throw new IllegalArgumentException("roll back");
        })).isInstanceOf(IllegalArgumentException.class).hasMessage("roll back");

        assertThat(transactionManager.physical()).containsExactly("rollback");
        assertThatThrownBy(() -> kept.getFirst().role()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(DEAD);
    }

    @Test
    void userId_WhenReadInAnAfterCommitSynchronization_Throws() {
        List<Throwable> failures = new ArrayList<>();

        inTransaction(() -> {
            HeldAccount held = held();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    failures.add(catchFailure(held::userId));
                }
            });
            return held;
        });

        assertThat(failures).singleElement().isInstanceOf(IllegalStateException.class)
                .extracting(Throwable::getMessage).asString().contains(DEAD);
    }

    @Test
    void userId_WhenReadInBeforeCommit_AnswersAndTheBindingCompletesBeforeThePhysicalCommit() {
        List<String> seen = new ArrayList<>();

        inTransaction(() -> {
            HeldAccount held = held();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    seen.add("beforeCommit read " + held.userId());
                }

                @Override
                public void beforeCompletion() {
                    seen.add("beforeCompletion with physical " + transactionManager.physical());
                }
            });
            return held;
        });

        assertThat(seen).containsExactly("beforeCommit read " + USER_ID, "beforeCompletion with physical []");
        assertThat(transactionManager.physical()).containsExactly("commit");
    }

    @Test
    void userId_WhenTheOuterProofIsReadInsideARequiresNewTransaction_ThrowsAndAnswersAgainAfterTheResume() {
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        requiresNew.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        List<Throwable> inside = new ArrayList<>();

        long resumed = inTransaction(() -> {
            HeldAccount held = held();
            requiresNew.executeWithoutResult(inner -> inside.add(catchFailure(held::userId)));
            return held.userId();
        });

        assertThat(inside).singleElement().isInstanceOf(IllegalStateException.class);
        assertThat(resumed).isEqualTo(USER_ID);
    }

    @Test
    void userId_WhenALambdaCapturesTheProofAndRunsLaterInTheSameTransaction_Answers() {
        long read = inTransaction(() -> {
            HeldAccount held = held();
            Supplier<Long> later = held::userId;
            return later.get();
        });

        assertThat(read).isEqualTo(USER_ID);
    }

    @Test
    void toStringEqualsAndHashCode_WhenTheProofIsDead_DoNotThrow() {
        HeldAccount held = inTransaction(this::held);

        assertThatCode(() -> {
            assertThat(held.toString()).contains("userId=" + USER_ID);
            assertThat(Set.of(held)).containsExactly(held);
        }).doesNotThrowAnyException();
    }

    @Test
    void lockedPlanner_WhenReadAfterTheTransactionCommitted_Throws() {
        UUID plannerId = UUID.randomUUID();
        LockedPlanner locked = inTransaction(() -> Proofs.underLock(new LockRequest.Planner(plannerId),
                witness -> LockedPlanner.of(witness, plannerId)));

        assertThatThrownBy(locked::id).isInstanceOf(IllegalStateException.class).hasMessageContaining(DEAD);
    }

    @Test
    void proofScope_WhenAProofMadeInsideIsReadAfterIt_Throws() {
        HeldAccount inside = ProofScope.around(this::held);

        assertThatThrownBy(inside::userId).isInstanceOf(IllegalStateException.class).hasMessageContaining(DEAD);
    }

    @Test
    void proofScope_WhenAProofIsMadeOutsideAnyScope_IsRefused() {
        assertThatThrownBy(this::held).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no active transaction");
    }

    private HeldAccount held() {
        return Proofs.underLock(new LockRequest.Account(USER_ID, Mode.SHARED),
                witness -> HeldAccount.of(witness, USER_ID, UserRole.NORMAL, null, null));
    }

    private <T> T inTransaction(Supplier<T> work) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction.execute(status -> work.get());
    }

    private static Throwable catchFailure(Runnable read) {
        try {
            read.run();
        } catch (IllegalStateException failure) {
            return failure;
        }
        throw new AssertionError("the read answered");
    }
}
