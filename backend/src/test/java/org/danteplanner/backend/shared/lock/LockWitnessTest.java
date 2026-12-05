package org.danteplanner.backend.shared.lock;

import java.util.UUID;

import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.UserRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(ProofScope.class)
class LockWitnessTest {

    private static final long USER_ID = 5L;
    private static final UUID PLANNER_ID = UUID.fromString("80000000-0000-4000-8000-000000000001");

    @Test
    void heldAccount_WhenTheWitnessIsForThatAccountExclusively_IsMade() {
        HeldAccount held = Proofs.underLock(new LockRequest.Account(USER_ID, Mode.EXCLUSIVE),
                witness -> HeldAccount.of(witness, USER_ID, UserRole.NORMAL, null, null));

        assertThat(held.userId()).isEqualTo(USER_ID);
    }

    @Test
    void heldAccount_WhenTheWitnessIsForAnotherAccount_IsRefusedAtOnce() {
        assertThatThrownBy(() -> Proofs.underLock(new LockRequest.Account(USER_ID, Mode.SHARED),
                witness -> HeldAccount.of(witness, USER_ID + 1, UserRole.NORMAL, null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not witness");
    }

    @Test
    void ownedAccount_WhenTheWitnessIsOnlyShared_IsRefusedAtOnce() {
        assertThatThrownBy(() -> Proofs.underLock(new LockRequest.Account(USER_ID, Mode.SHARED),
                witness -> OwnedAccount.of(witness, USER_ID, UserRole.NORMAL, null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not witness");
    }

    @Test
    void ownedAccount_WhenNarrowed_KeepsItsFacts() {
        OwnedAccount owned = Proofs.underLock(new LockRequest.Account(USER_ID, Mode.EXCLUSIVE),
                witness -> OwnedAccount.of(witness, USER_ID, UserRole.MODERATOR, null, null));

        assertThat(owned.asHeld()).isEqualTo(Proofs.underLock(new LockRequest.Account(USER_ID, Mode.SHARED),
                witness -> HeldAccount.of(witness, USER_ID, UserRole.MODERATOR, null, null)));
    }

    @Test
    void lockedPlanner_WhenTheWitnessIsForAnotherPlanner_IsRefusedAtOnce() {
        assertThatThrownBy(() -> Proofs.underLock(new LockRequest.Planner(PLANNER_ID),
                witness -> LockedPlanner.of(witness, UUID.randomUUID())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not witness");
    }

    @Test
    void lockedPlanner_WhenTheWitnessIsForAnAccount_IsRefusedAtOnce() {
        assertThatThrownBy(() -> Proofs.underLock(new LockRequest.Account(USER_ID, Mode.EXCLUSIVE),
                witness -> LockedPlanner.of(witness, PLANNER_ID)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not witness");
    }

    @Test
    void proofFactories_WhenGivenNoWitness_FailAtOnce() {
        assertThatThrownBy(() -> HeldAccount.of(null, USER_ID, UserRole.NORMAL, null, null))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("\"witness\" is null");
        assertThatThrownBy(() -> LockedPlanner.of(null, PLANNER_ID))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("\"witness\" is null");
    }
}
