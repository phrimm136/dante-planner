package org.danteplanner.backend.shared.lock;

import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.danteplanner.backend.shared.lock.LockOrder.Admission;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.support.StubTransactionManager;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LockOrderTest {

    private static final LockRequest SHARED_5 = new LockRequest.Account(5, Mode.SHARED);
    private static final LockRequest EXCLUSIVE_5 = new LockRequest.Account(5, Mode.EXCLUSIVE);
    private static final LockRequest SHARED_7 = new LockRequest.Account(7, Mode.SHARED);
    private static final LockRequest SHARED_9 = new LockRequest.Account(9, Mode.SHARED);
    private static final LockRequest PLANNER = new LockRequest.Planner(UUID.randomUUID());
    private static final LockRequest PLANNER_LOW = new LockRequest.Planner(new UUID(0x1000L, 0L));
    private static final LockRequest PLANNER_HIGH = new LockRequest.Planner(new UUID(0x2000L, 0L));
    private static final LockRequest PLANNERS_OF_5 = new LockRequest.PlannersOf(5);
    private static final UUID HIGH_BIT_CLEAR = UUID.fromString("7fffffff-ffff-4fff-bfff-ffffffffffff");
    private static final UUID HIGH_BIT_SET = UUID.fromString("80000000-0000-4000-8000-000000000000");

    private final List<String> statements = new ArrayList<>();

    private final StubTransactionManager transactionManager = new StubTransactionManager();

    @Test
    void admit_WhenALowerPlannerFollowsAHigherOne_Refuses() {
        assertThat(after(PLANNER_HIGH).admit(PLANNER_LOW)).isInstanceOf(Admission.Refused.class);
    }

    @Test
    void admit_WhenTheSamePlannerIsAskedAgain_Admits() {
        assertThat(after(PLANNER_LOW).admit(PLANNER_LOW)).isEqualTo(new Admission.Admitted(after(PLANNER_LOW)));
    }

    @Test
    void admit_WhenAHigherPlannerFollowsALowerOne_Admits() {
        assertThat(after(PLANNER_LOW).admit(PLANNER_HIGH)).isEqualTo(new Admission.Admitted(after(PLANNER_HIGH)));
    }

    @Test
    void admit_WhenAPlannerWithTheHighBitSetFollowsOneWithItClear_AdmitsAsMysqlSortsTheKey() {
        LockRequest clear = new LockRequest.Planner(HIGH_BIT_CLEAR);
        LockRequest set = new LockRequest.Planner(HIGH_BIT_SET);

        assertThat(after(clear).admit(set)).isEqualTo(new Admission.Admitted(after(set)));
        assertThat(after(set).admit(clear)).isInstanceOf(Admission.Refused.class);
    }

    @Test
    void compareStoredKeys_WhenTheHighBitDiffers_OrdersUnsignedWhereUuidCompareToOrdersSigned() {
        assertThat(LockOrder.compareStoredKeys(HIGH_BIT_CLEAR, HIGH_BIT_SET)).isNegative();
        assertThat(HIGH_BIT_CLEAR.compareTo(HIGH_BIT_SET)).isPositive();
    }

    @Test
    void compareStoredKeys_WhenOnlyTheLowHalfDiffersInItsHighBit_OrdersItUnsigned() {
        UUID lowClear = new UUID(0x1000L, 0x7fffffffffffffffL);
        UUID lowSet = new UUID(0x1000L, 0x8000000000000000L);

        assertThat(LockOrder.compareStoredKeys(lowClear, lowSet)).isNegative();
        assertThat(lowClear.compareTo(lowSet)).isPositive();
    }

    @Test
    void compareStoredKeys_WhenTheIdsAreEqual_AnswersZero() {
        assertThat(LockOrder.compareStoredKeys(HIGH_BIT_SET, UUID.fromString(HIGH_BIT_SET.toString()))).isZero();
    }

    @Test
    void admit_WhenAPlannerFollowsAnAccount_Admits() {
        assertThat(after(SHARED_5).admit(PLANNER))
                .isEqualTo(new Admission.Admitted(new LockOrder.After(PLANNER, Map.of(5L, Mode.SHARED))));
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
        assertThat(after(SHARED_5).admit(SHARED_7)).isEqualTo(new Admission.Admitted(
                new LockOrder.After(SHARED_7, Map.of(5L, Mode.SHARED, 7L, Mode.SHARED))));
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
    void admit_WhenAHeldAccountIsAskedAgainAfterAHigherOne_AnswersAlreadyHeld() {
        LockOrder afterNine = new LockOrder.After(SHARED_9, Map.of(5L, Mode.SHARED, 9L, Mode.SHARED));

        assertThat(afterNine.admit(SHARED_5)).isEqualTo(new Admission.AlreadyHeld());
    }

    @Test
    void admit_WhenAHeldSharedAccountIsAskedExclusivelyAfterAHigherOne_RefusesTheUpgrade() {
        LockOrder afterNine = new LockOrder.After(SHARED_9, Map.of(5L, Mode.SHARED, 9L, Mode.SHARED));

        assertThat(afterNine.admit(EXCLUSIVE_5)).isInstanceOf(Admission.Refused.class)
                .extracting(refused -> ((Admission.Refused) refused).reason()).asString().contains("upgrade");
    }

    @Test
    void admit_WhenAHeldAccountIsAskedAgainAfterAPlanner_AnswersAlreadyHeld() {
        LockOrder afterPlanner = new LockOrder.After(PLANNER, Map.of(5L, Mode.EXCLUSIVE));

        assertThat(afterPlanner.admit(SHARED_5)).isEqualTo(new Admission.AlreadyHeld());
    }

    @Test
    void admit_WhenEveryPlannerOfAnOwnerFollowsAnAccount_Admits() {
        assertThat(after(EXCLUSIVE_5).admit(PLANNERS_OF_5)).isEqualTo(new Admission.Admitted(
                new LockOrder.After(PLANNERS_OF_5, Map.of(5L, Mode.EXCLUSIVE))));
    }

    @Test
    void admit_WhenEveryPlannerOfAnOwnerIsTheFirstRequest_Admits() {
        assertThat(new LockOrder.Begun().admit(PLANNERS_OF_5))
                .isEqualTo(new Admission.Admitted(after(PLANNERS_OF_5)));
    }

    @Test
    void admit_WhenEveryPlannerOfAnOwnerFollowsAPlanner_Refuses() {
        assertThat(after(PLANNER).admit(PLANNERS_OF_5)).isInstanceOf(Admission.Refused.class);
    }

    @Test
    void admit_WhenANewAccountFollowsEveryPlannerOfAnOwner_Refuses() {
        assertThat(after(PLANNERS_OF_5).admit(SHARED_7)).isInstanceOf(Admission.Refused.class);
    }

    @Test
    void admit_WhenAPlannerFollowsEveryPlannerOfAnOwner_Refuses() {
        assertThat(after(PLANNERS_OF_5).admit(PLANNER)).isInstanceOf(Admission.Refused.class);
    }

    @Test
    void admit_WhenNoTransactionIsActive_Refuses() {
        assertThat(new LockOrder.Outside().admit(PLANNER)).isInstanceOf(Admission.Refused.class);
    }

    @Test
    void admit_WhenTheTransactionHasCompleted_Refuses() {
        assertThat(new LockOrder.Completed().admit(PLANNER)).isInstanceOf(Admission.Refused.class);
    }

    @Test
    void acquire_WhenNoTransactionIsActive_ThrowsWithoutAStatement() {
        assertThatThrownBy(() -> acquire(PLANNER))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no active transaction");
        assertThat(statements).isEmpty();
    }

    @Test
    void acquire_WhenTheTransactionRunsAtRepeatableRead_ThrowsWithoutAStatement() {
        assertThatThrownBy(() -> inTransaction(TransactionDefinition.ISOLATION_REPEATABLE_READ, () -> acquire(SHARED_5)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("READ_COMMITTED or SERIALIZABLE");
        assertThat(statements).isEmpty();
    }

    @Test
    void acquire_WhenTheTransactionRunsAtTheDefaultIsolation_ThrowsWithoutAStatement() {
        assertThatThrownBy(() -> inTransaction(TransactionDefinition.ISOLATION_DEFAULT, () -> acquire(SHARED_5)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DEFAULT");
        assertThat(statements).isEmpty();
    }

    @Test
    void acquire_WhenTheTransactionRunsAtReadCommittedOrSerializable_RunsTheStatement() {
        inTransaction(TransactionDefinition.ISOLATION_READ_COMMITTED, () -> acquire(SHARED_5));
        inTransaction(TransactionDefinition.ISOLATION_SERIALIZABLE, () -> acquire(SHARED_7));

        assertThat(statements).containsExactly(SHARED_5.toString(), SHARED_7.toString());
    }

    @Test
    void currentIsolation_WhenAJoiningTransactionDeclaresAnother_ReportsTheOutermostAndNullForTheDefault() {
        List<@Nullable Integer> seen = new ArrayList<>();
        TransactionTemplate joining = new TransactionTemplate(transactionManager);
        joining.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);

        inTransaction(TransactionDefinition.ISOLATION_READ_COMMITTED, () -> joining.executeWithoutResult(
                inner -> seen.add(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())));
        inTransaction(TransactionDefinition.ISOLATION_DEFAULT,
                () -> seen.add(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()));

        assertThat(seen).containsExactly(TransactionDefinition.ISOLATION_READ_COMMITTED, null);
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
    void acquire_WhenAccountsFiveThenNineThenFiveAgain_AdmitsAll() {
        inTransaction(() -> {
            acquire(SHARED_5);
            acquire(SHARED_9);
            acquire(SHARED_5);
        });

        assertThat(statements).containsExactly(SHARED_5.toString(), SHARED_9.toString(), SHARED_5.toString());
    }

    @Test
    void acquire_WhenAccountFiveFollowsNineWithoutBeingHeld_Refuses() {
        assertThatThrownBy(() -> inTransaction(() -> {
            acquire(SHARED_9);
            acquire(SHARED_5);
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("a lower account id");
        assertThat(statements).containsExactly(SHARED_9.toString());
    }

    @Test
    void acquire_WhenSharedFiveIsFollowedByExclusiveFive_RefusesTheUpgrade() {
        assertThatThrownBy(() -> inTransaction(() -> {
            acquire(SHARED_5);
            acquire(EXCLUSIVE_5);
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("upgrade");
        assertThat(statements).containsExactly(SHARED_5.toString());
    }

    @Test
    void acquire_WhenEveryPlannerOfAnOwnerFollowsItsAccount_RunsBothStatements() {
        inTransaction(() -> {
            acquire(EXCLUSIVE_5);
            acquire(PLANNERS_OF_5);
        });

        assertThat(statements).containsExactly(EXCLUSIVE_5.toString(), PLANNERS_OF_5.toString());
    }

    @Test
    void acquire_WhenAnAccountFollowsEveryPlannerOfAnOwner_Refuses() {
        assertThatThrownBy(() -> inTransaction(() -> {
            acquire(PLANNERS_OF_5);
            acquire(SHARED_7);
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(PLANNERS_OF_5.toString());
        assertThat(statements).containsExactly(PLANNERS_OF_5.toString());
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
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        requiresNew.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);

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
        return new LockOrder.After(request, switch (request) {
            case LockRequest.Account account -> Map.of(account.userId(), account.mode());
            case LockRequest.Planner planner -> Map.of();
            case LockRequest.PlannersOf all -> Map.of();
        });
    }

    private String acquire(LockRequest request) {
        return LockOrder.acquire(request, witness -> {
            statements.add(request.toString());
            return "proof " + request;
        });
    }

    private void inTransaction(Runnable work) {
        inTransaction(TransactionDefinition.ISOLATION_READ_COMMITTED, work);
    }

    private void inTransaction(int isolation, Runnable work) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(isolation);
        transaction.executeWithoutResult(status -> work.run());
    }
}
