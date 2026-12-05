package org.danteplanner.backend.support;

import java.time.Instant;
import java.util.function.ToIntFunction;

import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.service.UsersApiAdapter;

public final class AccountRows {

    private AccountRows() {
    }

    public static void softDelete(TransactionTemplate transactions, UserRepository users, long userId, Instant at,
            Instant scheduledAt) {
        oneRow(asOwner(transactions, users, userId, owned -> users.softDelete(owned, at, scheduledAt)));
    }

    public static void changeRole(TransactionTemplate transactions, UserRepository users, long userId,
            UserRole newRole, Instant now) {
        oneRow(asOwner(transactions, users, userId, owned -> users.changeRole(owned, newRole, now)));
    }

    private static int asOwner(TransactionTemplate transactions, UserRepository users, long userId,
            ToIntFunction<OwnedAccount> write) {
        TransactionTemplate readCommitted = new TransactionTemplate(transactions.getTransactionManager());
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return readCommitted.execute(status -> write.applyAsInt(
                Proofs.ownedAccount(UsersApiAdapter.toSummary(users.findById(userId).orElseThrow()))));
    }

    private static void oneRow(int rows) {
        if (rows != 1) {
            throw new IllegalStateException("a seeding write matched " + rows + " rows, not 1");
        }
    }
}
