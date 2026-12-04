package org.danteplanner.backend.shared.lock;

import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.danteplanner.backend.shared.lock.LockOrder.Admission;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LockOrderTest {

    private static final LockRequest SHARED_5 = new LockRequest.Account(5, Mode.SHARED);
    private static final LockRequest EXCLUSIVE_5 = new LockRequest.Account(5, Mode.EXCLUSIVE);
    private static final LockRequest SHARED_7 = new LockRequest.Account(7, Mode.SHARED);
    private static final LockRequest PLANNER = new LockRequest.Planner(UUID.randomUUID());

    private final List<String> statements = new ArrayList<>();

    @Test
    void admit_WhenAPlannerFollowsAnAccount_Admits() {
        assertThat(after(SHARED_5).admit(PLANNER)).isEqualTo(new Admission.Admitted(new LockOrder.After(PLANNER)));
    }

    @Test
    void admit_WhenAnAccountFollowsAPlanner_Refuses() {
        assertThat(after(PLANNER).admit(SHARED_5)).isInstanceOf(Admission.Refused.class);
    }

    @Test
    void admit_WhenAccountFiveFollowsAccountSeven_Refuses() {
        assertThat(after(SHARED_7).admit(SHARED_5)).isInstanceOf(Admission.Refused.class);
    }

    @Test
    void admit_WhenAccountSevenFollowsAccountFive_Admits() {
        assertThat(after(SHARED_5).admit(SHARED_7)).isEqualTo(new Admission.Admitted(new LockOrder.After(SHARED_7)));
    }

    @Test
    void admit_WhenAnExclusiveLockFollowsASharedOneOnTheSameAccount_RefusesTheUpgrade() {
        assertThat(after(SHARED_5).admit(EXCLUSIVE_5)).isInstanceOf(Admission.Refused.class)
                .extracting(refused -> ((Admission.Refused) refused).reason()).asString().contains("upgrade");
    }

    @Test
    void admit_WhenASharedLockFollowsAnExclusiveOneOnTheSameAccount_AnswersAlreadyHeld() {
        assertThat(after(EXCLUSIVE_5).admit(SHARED_5)).isEqualTo(new Admission.AlreadyHeld());
    }

    @Test
    void admit_WhenTheSameSharedLockIsAskedTwice_AnswersAlreadyHeld() {
        assertThat(after(SHARED_5).admit(SHARED_5)).isEqualTo(new Admission.AlreadyHeld());
    }

    @Test
    void admit_WhenNoTransactionIsActive_Refuses() {
        assertThat(new LockOrder.Outside().admit(PLANNER)).isInstanceOf(Admission.Refused.class);
    }

    @Test
    void acquire_WhenNoTransactionIsActive_ThrowsWithoutAStatement() {
        assertThatThrownBy(() -> acquire(PLANNER))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no active transaction");
        assertThat(statements).isEmpty();
    }

    @Test
    void acquire_WhenRefused_ThrowsNamingBothRequests() {
        assertThatThrownBy(() -> inTransaction(() -> {
            acquire(PLANNER);
            acquire(SHARED_5);
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(SHARED_5.toString())
                .hasMessageContaining(PLANNER.toString());
    }

    @Test
    void acquire_WhenTheAccountIsAlreadyHeld_RunsItsStatementAgainAndLeavesTheOrderUnchanged() {
        List<String> answers = new ArrayList<>();

        inTransaction(() -> {
            answers.add(acquire(EXCLUSIVE_5));
            answers.add(acquire(SHARED_5));
            answers.add(acquire(EXCLUSIVE_5));
        });

        assertThat(statements).containsExactly(EXCLUSIVE_5.toString(), SHARED_5.toString(), EXCLUSIVE_5.toString());
        assertThat(answers).containsExactly("proof " + EXCLUSIVE_5, "proof " + SHARED_5, "proof " + EXCLUSIVE_5);
    }

    @Test
    void acquire_WhenASharedAccountIsHeldAgain_StillRefusesTheUpgrade() {
        assertThatThrownBy(() -> inTransaction(() -> {
            acquire(SHARED_5);
            acquire(SHARED_5);
            acquire(EXCLUSIVE_5);
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("upgrade");
        assertThat(statements).containsExactly(SHARED_5.toString(), SHARED_5.toString());
    }

    @Test
    void acquire_WhenTheTransactionHasCompleted_StartsTheNextOneEmpty() {
        inTransaction(() -> acquire(SHARED_7));
        inTransaction(() -> acquire(SHARED_5));

        assertThat(statements).containsExactly(SHARED_7.toString(), SHARED_5.toString());
        assertThat(TransactionSynchronizationManager.getResourceMap()).isEmpty();
    }

    @Test
    void acquire_WhenARequiresNewTransactionRunsInside_KeepsAnOrderOfItsOwnAndResumesTheOuter() {
        TransactionTemplate requiresNew = new TransactionTemplate(new StubTransactionManager());
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        assertThatThrownBy(() -> inTransaction(() -> {
            acquire(SHARED_7);
            requiresNew.executeWithoutResult(inner -> acquire(SHARED_5));
            acquire(SHARED_5);
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(SHARED_7.toString());
        assertThat(statements).containsExactly(SHARED_7.toString(), SHARED_5.toString());
    }

    private static LockOrder after(LockRequest request) {
        return new LockOrder.After(request);
    }

    private String acquire(LockRequest request) {
        return LockOrder.acquire(request, () -> {
            statements.add(request.toString());
            return "proof " + request;
        });
    }

    private void inTransaction(Runnable work) {
        new TransactionTemplate(new StubTransactionManager()).executeWithoutResult(status -> work.run());
    }

    private static final class StubTransactionManager extends AbstractPlatformTransactionManager {

        private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

        @Override
        protected Object doGetTransaction() {
            return DEPTH.get();
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return (Integer) transaction > 0;
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            DEPTH.set(DEPTH.get() + 1);
        }

        @Override
        protected Object doSuspend(Object transaction) {
            return transaction;
        }

        @Override
        protected void doResume(Object transaction, Object suspendedResources) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            DEPTH.set(DEPTH.get() - 1);
        }
    }
}
