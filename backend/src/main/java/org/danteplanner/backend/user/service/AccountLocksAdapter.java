package org.danteplanner.backend.user.service;

import org.springframework.stereotype.Service;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.exception.AccountDeletedException;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.repository.UserRepository.AccountLockRow;

@Service
public class AccountLocksAdapter implements AccountLocks {

    private final UserRepository userRepository;

    public AccountLocksAdapter(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    public HeldAccount hold(long userId) {
        return LockOrder.acquire(new LockRequest.Account(userId, Mode.SHARED), () -> {
            AccountLockRow row = Option.from(userRepository.holdActiveRow(userId))
                    .orElseThrow(() -> new AccountDeletedException(userId));
            return HeldAccount.of(row.getId(), row.getRole(), row.getBannedAt(), row.getTimeoutUntil());
        }, AccountLocksAdapter::heldOf);
    }

    @Override
    public OwnedAccount own(long userId) {
        return LockOrder.acquire(new LockRequest.Account(userId, Mode.EXCLUSIVE), () -> {
            AccountLockRow row = Option.from(userRepository.ownActiveRow(userId))
                    .orElseThrow(() -> new AccountDeletedException(userId));
            return OwnedAccount.of(row.getId(), row.getRole(), row.getBannedAt(), row.getTimeoutUntil());
        }, OwnedAccount.class::cast);
    }

    private static HeldAccount heldOf(Object proof) {
        return switch (proof) {
            case OwnedAccount owned -> owned.asHeld();
            case HeldAccount held -> held;
            default -> throw new IllegalStateException("not an account proof: " + proof);
        };
    }
}
