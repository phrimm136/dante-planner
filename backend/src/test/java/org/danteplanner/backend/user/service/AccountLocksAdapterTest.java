package org.danteplanner.backend.user.service;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import java.time.Instant;
import java.util.Optional;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.exception.AccountDeletedException;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.repository.UserRepository.AccountLockRow;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AccountLocksAdapterTest {

    private static final long USER_ID = 5L;

    private static final Instant BANNED_AT = Instant.parse("2026-11-01T00:00:00Z");

    private static final Instant TIMEOUT_UNTIL = Instant.parse("2026-12-01T00:00:00Z");

    @Mock
    private UserRepository userRepository;

    @AfterEach
    void endTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationUtils.invokeAfterCompletion(
                    TransactionSynchronizationManager.getSynchronizations(), TransactionSynchronization.STATUS_COMMITTED);
            TransactionSynchronizationManager.clear();
        }
    }

    @Test
    void hold_WhenTheAccountIsActive_ReadsTheSharedLockRowAndCarriesItsFacts() {
        beginTransaction();
        when(userRepository.holdActiveRow(USER_ID))
                .thenReturn(Optional.of(new Row(USER_ID, UserRole.MODERATOR, BANNED_AT, TIMEOUT_UNTIL)));

        HeldAccount held = adapter().hold(USER_ID);

        assertThat(held).isEqualTo(HeldAccount.of(USER_ID, UserRole.MODERATOR, BANNED_AT, TIMEOUT_UNTIL));
        assertThat(held.bannedAt()).isEqualTo(new Option.Some<>(BANNED_AT));
        verify(userRepository).holdActiveRow(USER_ID);
        verifyNoMoreInteractions(userRepository);
    }

    @Test
    void hold_WhenTheAccountIsDeactivatedOrMissing_ThrowsAccountDeleted() {
        beginTransaction();
        when(userRepository.holdActiveRow(USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> adapter().hold(USER_ID))
                .isInstanceOf(AccountDeletedException.class)
                .hasMessage("Account with ID " + USER_ID + " has been deleted");
    }

    @Test
    void own_WhenTheAccountIsActive_ReadsTheExclusiveLockRowAndCarriesItsFacts() {
        beginTransaction();
        when(userRepository.ownActiveRow(USER_ID)).thenReturn(Optional.of(new Row(USER_ID, UserRole.NORMAL, null, null)));

        OwnedAccount owned = adapter().own(USER_ID);

        assertThat(owned).isEqualTo(OwnedAccount.of(USER_ID, UserRole.NORMAL, null, null));
        verify(userRepository).ownActiveRow(USER_ID);
        verifyNoMoreInteractions(userRepository);
    }

    @Test
    void own_WhenTheAccountIsDeactivatedOrMissing_ThrowsAccountDeleted() {
        beginTransaction();
        when(userRepository.ownActiveRow(USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> adapter().own(USER_ID))
                .isInstanceOf(AccountDeletedException.class)
                .hasMessage("Account with ID " + USER_ID + " has been deleted");
    }

    @Test
    void hold_WhenTheAccountIsAlreadyOwned_AnswersTheOwnedFactsWithoutASecondStatement() {
        beginTransaction();
        when(userRepository.ownActiveRow(USER_ID))
                .thenReturn(Optional.of(new Row(USER_ID, UserRole.NORMAL, BANNED_AT, null)));
        AccountLocksAdapter adapter = adapter();
        OwnedAccount owned = adapter.own(USER_ID);

        HeldAccount held = adapter.hold(USER_ID);

        assertThat(held).isEqualTo(owned.asHeld());
        verify(userRepository).ownActiveRow(USER_ID);
        verifyNoMoreInteractions(userRepository);
    }

    @Test
    void own_WhenTheAccountIsAlreadyHeldShared_ThrowsForTheUpgrade() {
        beginTransaction();
        when(userRepository.holdActiveRow(USER_ID))
                .thenReturn(Optional.of(new Row(USER_ID, UserRole.NORMAL, null, null)));
        AccountLocksAdapter adapter = adapter();
        adapter.hold(USER_ID);

        assertThatThrownBy(() -> adapter.own(USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("upgrade");
        verify(userRepository).holdActiveRow(USER_ID);
        verifyNoMoreInteractions(userRepository);
    }

    @Test
    void hold_WhenALowerIdFollowsAHigherOne_ThrowsWithoutAStatement() {
        beginTransaction();
        when(userRepository.holdActiveRow(USER_ID + 1))
                .thenReturn(Optional.of(new Row(USER_ID + 1, UserRole.NORMAL, null, null)));
        AccountLocksAdapter adapter = adapter();
        adapter.hold(USER_ID + 1);

        assertThatThrownBy(() -> adapter.hold(USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("userId=" + USER_ID)
                .hasMessageContaining("userId=" + (USER_ID + 1));
        verify(userRepository).holdActiveRow(USER_ID + 1);
        verifyNoMoreInteractions(userRepository);
    }

    @Test
    void hold_WhenNoTransactionIsActive_ThrowsWithoutAStatement() {
        assertThatThrownBy(() -> adapter().hold(USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no active transaction");
        verifyNoInteractions(userRepository);
    }

    private AccountLocksAdapter adapter() {
        return new AccountLocksAdapter(userRepository);
    }

    private static void beginTransaction() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    private record Row(Long getId, UserRole getRole, @Nullable Instant getBannedAt, @Nullable Instant getTimeoutUntil)
            implements AccountLockRow {
    }
}
