package org.danteplanner.backend.user.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Tuple;

import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.function.LongFunction;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.AnyLifeOutcome;
import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.HoldOutcome;
import org.danteplanner.backend.user.api.OwnOutcome;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableAccount;
import org.danteplanner.backend.user.api.PurgeableOutcome;
import org.danteplanner.backend.user.api.UserNotFoundException;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.entity.AccountLife;
import org.danteplanner.backend.user.exception.AccountDeletedException;

@Repository
class AccountLocksImpl implements AccountLocks {

    private static final String FACTS = "SELECT u.id AS id, u.role AS role, u.bannedAt AS bannedAt,"
            + " u.timeoutUntil AS timeoutUntil";

    private static final String ACTIVE_ROW = FACTS + " FROM User u WHERE u.id = :id AND u.deletedAt IS NULL";

    private static final String ANY_LIFE_ROW = FACTS + ", u.deletedAt AS deletedAt,"
            + " u.permanentDeleteScheduledAt AS purgeAt FROM User u WHERE u.id = :id";

    private static final String PURGEABLE_ROW = "SELECT u.id AS id FROM User u WHERE u.id = :id"
            + " AND u.deletedAt IS NOT NULL AND u.permanentDeleteScheduledAt IS NOT NULL"
            + " AND u.permanentDeleteScheduledAt < :cutoff";

    private final EntityManager entityManager;

    AccountLocksImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public HeldAccount hold(long userId) {
        return held(userId, AccountDeletedException::new);
    }

    @Override
    public OwnedAccount own(long userId) {
        return owned(userId, AccountDeletedException::new);
    }

    @Override
    public HeldAccount holdNamed(long userId) {
        return held(userId, UserNotFoundException::new);
    }

    @Override
    public HoldOutcome holdIfActive(long userId) {
        return LockOrder.acquire(new LockRequest.Account(userId, Mode.SHARED), witness -> switch (Option.from(
                lockedRows(ACTIVE_ROW, userId, LockModeType.PESSIMISTIC_READ).stream().findFirst())) {
            case Option.Some<Tuple>(Tuple row) -> new HoldOutcome.Held(heldOf(witness, row));
            case Option.None<Tuple> none -> new HoldOutcome.Inactive();
        });
    }

    @Override
    public OwnedAccount ownNamed(long userId) {
        return owned(userId, UserNotFoundException::new);
    }

    @Override
    public OwnOutcome ownIfActive(long userId) {
        return LockOrder.acquire(new LockRequest.Account(userId, Mode.EXCLUSIVE), witness -> switch (Option.from(
                lockedRows(ACTIVE_ROW, userId, LockModeType.PESSIMISTIC_WRITE).stream().findFirst())) {
            case Option.Some<Tuple>(Tuple row) -> new OwnOutcome.Owned(ownedOf(witness, row));
            case Option.None<Tuple> none -> new OwnOutcome.Inactive();
        });
    }

    @Override
    public AnyLifeOutcome ownAnyLife(long userId) {
        return LockOrder.acquire(new LockRequest.Account(userId, Mode.EXCLUSIVE), witness -> {
            Tuple row = lockedRow(ANY_LIFE_ROW, userId, LockModeType.PESSIMISTIC_WRITE, UserNotFoundException::new);
            return switch (AccountLife.of(row.get("deletedAt", Instant.class), row.get("purgeAt", Instant.class))) {
                case AccountLife.Live live -> new AnyLifeOutcome.Live(ownedOf(witness, row));
                case AccountLife.Deactivated deactivated -> new AnyLifeOutcome.Deactivated(
                        DeactivatedAccount.of(witness, row.get("id", Long.class), deactivated.purgeAt()));
            };
        });
    }

    @Override
    public PurgeableOutcome ownPurgeable(long userId, Instant cutoff) {
        return LockOrder.acquire(new LockRequest.Account(userId, Mode.EXCLUSIVE), witness -> {
            Option<Tuple> purgeable = Option.from(entityManager.createQuery(PURGEABLE_ROW, Tuple.class)
                    .setParameter("id", userId)
                    .setParameter("cutoff", cutoff)
                    .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                    .getResultList()
                    .stream()
                    .findFirst());
            return switch (purgeable) {
                case Option.Some<Tuple>(Tuple row) ->
                        new PurgeableOutcome.Purgeable(PurgeableAccount.of(witness, row.get("id", Long.class)));
                case Option.None<Tuple> none -> new PurgeableOutcome.NotPurgeable();
            };
        });
    }

    private HeldAccount held(long userId, LongFunction<RuntimeException> absent) {
        return LockOrder.acquire(new LockRequest.Account(userId, Mode.SHARED), witness ->
                heldOf(witness, lockedRow(ACTIVE_ROW, userId, LockModeType.PESSIMISTIC_READ, absent)));
    }

    private static HeldAccount heldOf(Witness witness, Tuple row) {
        return HeldAccount.of(witness, row.get("id", Long.class), row.get("role", UserRole.class),
                row.get("bannedAt", Instant.class), row.get("timeoutUntil", Instant.class));
    }

    private OwnedAccount owned(long userId, LongFunction<RuntimeException> absent) {
        return LockOrder.acquire(new LockRequest.Account(userId, Mode.EXCLUSIVE), witness ->
                ownedOf(witness, lockedRow(ACTIVE_ROW, userId, LockModeType.PESSIMISTIC_WRITE, absent)));
    }

    private static OwnedAccount ownedOf(Witness witness, Tuple row) {
        return OwnedAccount.of(witness, row.get("id", Long.class), row.get("role", UserRole.class),
                row.get("bannedAt", Instant.class), row.get("timeoutUntil", Instant.class));
    }

    private Tuple lockedRow(String statement, long userId, LockModeType mode, LongFunction<RuntimeException> absent) {
        return Option.from(lockedRows(statement, userId, mode).stream().findFirst())
                .orElseThrow(() -> absent.apply(userId));
    }

    private List<Tuple> lockedRows(String statement, long userId, LockModeType mode) {
        return entityManager.createQuery(statement, Tuple.class)
                .setParameter("id", userId)
                .setLockMode(mode)
                .getResultList();
    }
}
