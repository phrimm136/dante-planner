package org.danteplanner.backend.user.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Tuple;

import org.springframework.stereotype.Repository;

import java.time.Instant;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.exception.AccountDeletedException;

@Repository
class AccountLocksImpl implements AccountLocks {

    private static final String ACCOUNT_LOCK_ROW = "SELECT u.id AS id, u.role AS role, u.bannedAt AS bannedAt,"
            + " u.timeoutUntil AS timeoutUntil FROM User u WHERE u.id = :id AND u.deletedAt IS NULL";

    private final EntityManager entityManager;

    AccountLocksImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public HeldAccount hold(long userId) {
        return LockOrder.acquire(new LockRequest.Account(userId, Mode.SHARED), witness -> {
            Tuple row = activeRow(userId, LockModeType.PESSIMISTIC_READ);
            return HeldAccount.of(witness, row.get("id", Long.class), row.get("role", UserRole.class),
                    row.get("bannedAt", Instant.class), row.get("timeoutUntil", Instant.class));
        });
    }

    @Override
    public OwnedAccount own(long userId) {
        return LockOrder.acquire(new LockRequest.Account(userId, Mode.EXCLUSIVE), witness -> {
            Tuple row = activeRow(userId, LockModeType.PESSIMISTIC_WRITE);
            return OwnedAccount.of(witness, row.get("id", Long.class), row.get("role", UserRole.class),
                    row.get("bannedAt", Instant.class), row.get("timeoutUntil", Instant.class));
        });
    }

    private Tuple activeRow(long userId, LockModeType mode) {
        return Option.from(entityManager.createQuery(ACCOUNT_LOCK_ROW, Tuple.class)
                        .setParameter("id", userId)
                        .setLockMode(mode)
                        .getResultList()
                        .stream()
                        .findFirst())
                .orElseThrow(() -> new AccountDeletedException(userId));
    }
}
