package org.danteplanner.backend.support;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.function.Function;

import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.UserSummary;

public final class Proofs {

    private Proofs() {
    }

    public static HeldAccount heldAccount(UserSummary user) {
        return underLock(new LockRequest.Account(user.id(), Mode.SHARED),
                witness -> HeldAccount.of(witness, user.id(), user.role(), user.bannedAt(), user.timeoutUntil()));
    }

    public static OwnedAccount ownedAccount(UserSummary user) {
        return underLock(new LockRequest.Account(user.id(), Mode.EXCLUSIVE),
                witness -> OwnedAccount.of(witness, user.id(), user.role(), user.bannedAt(), user.timeoutUntil()));
    }

    public static <P> P underLock(LockRequest request, Function<Witness, P> statement) {
        boolean opensSynchronization = !TransactionSynchronizationManager.isSynchronizationActive();
        boolean opensOrder = !TransactionSynchronizationManager.hasResource(LockOrder.Binding.class);
        boolean wasActive = TransactionSynchronizationManager.isActualTransactionActive();
        if (opensSynchronization) {
            TransactionSynchronizationManager.initSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            return LockOrder.acquire(request, statement);
        } finally {
            if (opensOrder) {
                TransactionSynchronizationManager.unbindResourceIfPossible(LockOrder.Binding.class);
            }
            TransactionSynchronizationManager.setActualTransactionActive(wasActive);
            if (opensSynchronization) {
                TransactionSynchronizationManager.clearSynchronization();
            }
        }
    }
}
