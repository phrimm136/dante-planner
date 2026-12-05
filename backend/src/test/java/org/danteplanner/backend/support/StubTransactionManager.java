package org.danteplanner.backend.support;

import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.util.ArrayList;
import java.util.List;

public final class StubTransactionManager extends AbstractPlatformTransactionManager {

    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

    private final List<String> physical = new ArrayList<>();

    public List<String> physical() {
        return List.copyOf(physical);
    }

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
        physical.add("commit");
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
        physical.add("rollback");
    }

    @Override
    protected void doCleanupAfterCompletion(Object transaction) {
        DEPTH.set(DEPTH.get() - 1);
    }
}
