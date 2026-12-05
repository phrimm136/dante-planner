package org.danteplanner.backend.user.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.OwnThread;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.user.api.AnyLifeOutcome;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnOutcome;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableOutcome;
import org.danteplanner.backend.user.api.UserNotFoundException;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.exception.AccountDeletedException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, ProofScope.class})
class AccountLocksImplTest {

    private static final long USER_ID = 5L;

    private static final Instant BANNED_AT = Instant.parse("2026-11-01T00:00:00Z");

    private static final Instant TIMEOUT_UNTIL = Instant.parse("2026-12-01T00:00:00Z");

    @Mock
    private EntityManager entityManager;

    @Mock
    private TypedQuery<Tuple> query;

    @Mock
    private Tuple row;

    @Test
    void hold_WhenTheAccountIsActive_ReadsTheRowUnderASharedLockAndCarriesItsFacts() {
        rowReads(USER_ID, UserRole.MODERATOR, BANNED_AT, TIMEOUT_UNTIL);

        HeldAccount held = locks().hold(USER_ID);

        assertThat(held).isEqualTo(Proofs.underLock(new LockRequest.Account(USER_ID, Mode.SHARED),
                witness -> HeldAccount.of(witness, USER_ID, UserRole.MODERATOR, BANNED_AT, TIMEOUT_UNTIL)));
        assertThat(held.bannedAt()).isEqualTo(new Option.Some<>(BANNED_AT));
        verify(query).setParameter("id", USER_ID);
        verify(query).setLockMode(LockModeType.PESSIMISTIC_READ);
    }

    @Test
    void hold_WhenTheAccountIsDeactivatedOrMissing_ThrowsAccountDeleted() {
        queryAnswers(List.of());

        assertThatThrownBy(() -> locks().hold(USER_ID))
                .isInstanceOf(AccountDeletedException.class)
                .hasMessage("Account with ID " + USER_ID + " has been deleted");
    }

    @Test
    void own_WhenTheAccountIsActive_ReadsTheRowUnderAnExclusiveLockAndCarriesItsFacts() {
        rowReads(USER_ID, UserRole.NORMAL, null, null);

        OwnedAccount owned = locks().own(USER_ID);

        assertThat(owned).isEqualTo(Proofs.underLock(new LockRequest.Account(USER_ID, Mode.EXCLUSIVE),
                witness -> OwnedAccount.of(witness, USER_ID, UserRole.NORMAL, null, null)));
        verify(query).setLockMode(LockModeType.PESSIMISTIC_WRITE);
    }

    @Test
    void own_WhenTheAccountIsDeactivatedOrMissing_ThrowsAccountDeleted() {
        queryAnswers(List.of());

        assertThatThrownBy(() -> locks().own(USER_ID))
                .isInstanceOf(AccountDeletedException.class)
                .hasMessage("Account with ID " + USER_ID + " has been deleted");
    }

    @Test
    void hold_WhenTheAccountIsAlreadyOwned_RunsItsStatementAgainAndLeavesTheOrderUnchanged() {
        rowReads(USER_ID, UserRole.NORMAL, BANNED_AT, null);
        AccountLocksImpl locks = locks();
        OwnedAccount owned = locks.own(USER_ID);

        HeldAccount held = locks.hold(USER_ID);
        OwnedAccount ownedAgain = locks.own(USER_ID);

        assertThat(held).isEqualTo(owned.asHeld());
        assertThat(ownedAgain).isEqualTo(owned);
        InOrder statements = inOrder(query);
        statements.verify(query).setLockMode(LockModeType.PESSIMISTIC_WRITE);
        statements.verify(query).setLockMode(LockModeType.PESSIMISTIC_READ);
        statements.verify(query).setLockMode(LockModeType.PESSIMISTIC_WRITE);
        verify(query, times(3)).getResultList();
    }

    @Test
    void own_WhenTheAccountIsAlreadyHeldShared_ThrowsForTheUpgrade() {
        rowReads(USER_ID, UserRole.NORMAL, null, null);
        AccountLocksImpl locks = locks();
        locks.hold(USER_ID);
        locks.hold(USER_ID);

        assertThatThrownBy(() -> locks.own(USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("upgrade");
        verify(query, times(2)).setLockMode(LockModeType.PESSIMISTIC_READ);
        verify(query, times(2)).getResultList();
    }

    @Test
    void hold_WhenALowerIdFollowsAHigherOne_ThrowsWithoutAStatement() {
        rowReads(USER_ID + 1, UserRole.NORMAL, null, null);
        AccountLocksImpl locks = locks();
        locks.hold(USER_ID + 1);

        assertThatThrownBy(() -> locks.hold(USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("userId=" + USER_ID)
                .hasMessageContaining("userId=" + (USER_ID + 1));
        verify(query).setParameter("id", USER_ID + 1);
        verify(query, times(1)).getResultList();
    }

    @Test
    void hold_WhenNoTransactionIsActive_ThrowsWithoutAStatement() {
        CompletableFuture<HeldAccount> outside = OwnThread.supply(() -> locks().hold(USER_ID));

        assertThatThrownBy(() -> Hang.get(outside, "a hold on a thread with no transaction"))
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no active transaction");
        verifyNoInteractions(entityManager);
    }

    @Test
    void holdNamed_WhenTheAccountIsDeactivatedOrMissing_ThrowsUserNotFound() {
        queryAnswers(List.of());

        assertThatThrownBy(() -> locks().holdNamed(USER_ID))
                .isInstanceOf(UserNotFoundException.class)
                .hasMessageContaining(String.valueOf(USER_ID));
    }

    @Test
    void ownNamed_WhenTheAccountIsActive_ReadsTheRowUnderAnExclusiveLock() {
        rowReads(USER_ID, UserRole.ADMIN, null, null);

        OwnedAccount owned = locks().ownNamed(USER_ID);

        assertThat(owned.role()).isEqualTo(UserRole.ADMIN);
        verify(query).setLockMode(LockModeType.PESSIMISTIC_WRITE);
    }

    @Test
    void ownIfActive_WhenTheAccountIsActive_ReadsTheRowUnderAnExclusiveLockAndAnswersOwned() {
        rowReads(USER_ID, UserRole.MODERATOR, BANNED_AT, TIMEOUT_UNTIL);

        OwnOutcome outcome = locks().ownIfActive(USER_ID);

        assertThat(outcome).isEqualTo(new OwnOutcome.Owned(Proofs.underLock(
                new LockRequest.Account(USER_ID, Mode.EXCLUSIVE),
                witness -> OwnedAccount.of(witness, USER_ID, UserRole.MODERATOR, BANNED_AT, TIMEOUT_UNTIL))));
        verify(query).setParameter("id", USER_ID);
        verify(query).setLockMode(LockModeType.PESSIMISTIC_WRITE);
    }

    @Test
    void ownIfActive_WhenTheAccountIsDeactivatedOrMissing_AnswersInactive() {
        queryAnswers(List.of());

        assertThat(locks().ownIfActive(USER_ID)).isEqualTo(new OwnOutcome.Inactive());
        verify(query).setLockMode(LockModeType.PESSIMISTIC_WRITE);
    }

    @Test
    void ownAnyLife_WhenTheAccountIsLive_AnswersLiveWithItsFacts() {
        rowReads(USER_ID, UserRole.MODERATOR, null, TIMEOUT_UNTIL);
        lifeReads(null, null);

        AnyLifeOutcome outcome = locks().ownAnyLife(USER_ID);

        assertThat(outcome).isEqualTo(new AnyLifeOutcome.Live(Proofs.underLock(
                new LockRequest.Account(USER_ID, Mode.EXCLUSIVE),
                witness -> OwnedAccount.of(witness, USER_ID, UserRole.MODERATOR, null, TIMEOUT_UNTIL))));
        verify(query).setLockMode(LockModeType.PESSIMISTIC_WRITE);
    }

    @Test
    void ownAnyLife_WhenTheAccountIsDeactivated_AnswersDeactivatedWithItsPurgeInstant() {
        queryAnswers(List.of(row));
        when(row.get("id", Long.class)).thenReturn(USER_ID);
        lifeReads(BANNED_AT, TIMEOUT_UNTIL);

        AnyLifeOutcome outcome = locks().ownAnyLife(USER_ID);

        assertThat(outcome).isInstanceOfSatisfying(AnyLifeOutcome.Deactivated.class,
                deactivated -> assertThat(deactivated.account().purgeAt()).isEqualTo(TIMEOUT_UNTIL));
    }

    @Test
    void ownAnyLife_WhenTheRowIsMissing_ThrowsUserNotFound() {
        queryAnswers(List.of());

        assertThatThrownBy(() -> locks().ownAnyLife(USER_ID)).isInstanceOf(UserNotFoundException.class)
                .hasMessage("User not found with id: " + USER_ID);
    }

    @Test
    void ownPurgeable_WhenTheLockingReadFindsTheRow_AnswersPurgeable() {
        purgeableAnswers(List.of(row));
        when(row.get("id", Long.class)).thenReturn(USER_ID);

        PurgeableOutcome outcome = locks().ownPurgeable(USER_ID, TIMEOUT_UNTIL);

        assertThat(outcome).isInstanceOfSatisfying(PurgeableOutcome.Purgeable.class,
                purgeable -> assertThat(purgeable.account().userId()).isEqualTo(USER_ID));
        verify(query).setParameter("cutoff", TIMEOUT_UNTIL);
        verify(query).setLockMode(LockModeType.PESSIMISTIC_WRITE);
    }

    @Test
    void ownPurgeable_WhenTheLockingReadFindsNothing_AnswersNotPurgeable() {
        purgeableAnswers(List.of());

        assertThat(locks().ownPurgeable(USER_ID, TIMEOUT_UNTIL)).isEqualTo(new PurgeableOutcome.NotPurgeable());
    }

    private AccountLocksImpl locks() {
        return new AccountLocksImpl(entityManager);
    }

    private void rowReads(long id, UserRole role, @Nullable Instant bannedAt, @Nullable Instant timeoutUntil) {
        queryAnswers(List.of(row));
        when(row.get("id", Long.class)).thenReturn(id);
        when(row.get("role", UserRole.class)).thenReturn(role);
        when(row.get("bannedAt", Instant.class)).thenReturn(bannedAt);
        when(row.get("timeoutUntil", Instant.class)).thenReturn(timeoutUntil);
    }

    private void lifeReads(@Nullable Instant deletedAt, @Nullable Instant purgeAt) {
        when(row.get("deletedAt", Instant.class)).thenReturn(deletedAt);
        when(row.get("purgeAt", Instant.class)).thenReturn(purgeAt);
    }

    private void purgeableAnswers(List<Tuple> rows) {
        when(query.setParameter(eq("cutoff"), any())).thenReturn(query);
        queryAnswers(rows);
    }

    private void queryAnswers(List<Tuple> rows) {
        when(entityManager.createQuery(anyString(), eq(Tuple.class))).thenReturn(query);
        when(query.setParameter(eq("id"), any())).thenReturn(query);
        when(query.setLockMode(any())).thenReturn(query);
        when(query.getResultList()).thenReturn(rows);
    }
}
