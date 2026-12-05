package org.danteplanner.backend.shared.lock;

import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.danteplanner.backend.shared.MutableState;

public sealed interface LockOrder {

    record Outside() implements LockOrder {
    }

    record Unisolated(String isolation) implements LockOrder {
    }

    record Begun() implements LockOrder {
    }

    record After(LockRequest last, Map<Long, Mode> accounts) implements LockOrder {

        public After {
            accounts = Map.copyOf(accounts);
        }
    }

    record Completed() implements LockOrder {
    }

    enum Mode {
        SHARED,
        EXCLUSIVE
    }

    sealed interface LockRequest {

        record Account(long userId, Mode mode) implements LockRequest {
        }

        record Planner(UUID id) implements LockRequest {
        }

        record PlannersOf(long userId) implements LockRequest {
        }
    }

    sealed interface Admission {

        record Admitted(LockOrder next) implements Admission {
        }

        record AlreadyHeld() implements Admission {
        }

        record Refused(String reason) implements Admission {
        }
    }

    default Admission admit(LockRequest request) {
        return switch (this) {
            case Outside outside -> refused(request, "no active transaction");
            case Unisolated(String isolation) -> refused(request, "the transaction runs at " + isolation
                    + " isolation, where a read after the lock wait sees a snapshot taken before it;"
                    + " declare READ_COMMITTED or SERIALIZABLE");
            case Completed completed -> refused(request, "the transaction has completed");
            case Begun begun -> admitted(Map.of(), request);
            case After after -> after(after, request);
        };
    }

    private static Admission after(After held, LockRequest request) {
        return switch (request) {
            case LockRequest.Account account -> nextAccount(held, account);
            case LockRequest.Planner planner -> switch (held.last()) {
                case LockRequest.Account account -> admitted(held.accounts(), planner);
                case LockRequest.Planner last -> nextPlanner(held, last, planner);
                case LockRequest.PlannersOf all -> refused(planner, "a planner after " + all);
            };
            case LockRequest.PlannersOf all -> switch (held.last()) {
                case LockRequest.Account account -> admitted(held.accounts(), all);
                case LockRequest.Planner planner -> refused(all, "every planner of an owner after " + planner);
                case LockRequest.PlannersOf other -> refused(all, "every planner of an owner after " + other);
            };
        };
    }

    private static Admission nextPlanner(After held, LockRequest.Planner last, LockRequest.Planner requested) {
        return compareStoredKeys(requested.id(), last.id()) < 0
                ? refused(requested, "a lower planner id after " + last)
                : admitted(held.accounts(), requested);
    }

    static int compareStoredKeys(UUID left, UUID right) {
        int high = Long.compareUnsigned(left.getMostSignificantBits(), right.getMostSignificantBits());
        return high != 0
                ? high
                : Long.compareUnsigned(left.getLeastSignificantBits(), right.getLeastSignificantBits());
    }

    private static Admission nextAccount(After held, LockRequest.Account requested) {
        if (held.accounts().containsKey(requested.userId())) {
            return held.accounts().get(requested.userId()) == Mode.SHARED && requested.mode() == Mode.EXCLUSIVE
                    ? refused(requested, "an upgrade of the shared lock held on account " + requested.userId())
                    : new Admission.AlreadyHeld();
        }
        return switch (held.last()) {
            case LockRequest.Account last -> requested.userId() < last.userId()
                    ? refused(requested, "a lower account id after " + last)
                    : admitted(held.accounts(), requested);
            case LockRequest.Planner planner -> refused(requested, "an account after " + planner);
            case LockRequest.PlannersOf all -> refused(requested, "an account after " + all);
        };
    }

    private static Admission admitted(Map<Long, Mode> accounts, LockRequest request) {
        return new Admission.Admitted(new After(request, switch (request) {
            case LockRequest.Account account -> withAccount(accounts, account);
            case LockRequest.Planner planner -> accounts;
            case LockRequest.PlannersOf all -> accounts;
        }));
    }

    private static Map<Long, Mode> withAccount(Map<Long, Mode> accounts, LockRequest.Account account) {
        Map<Long, Mode> held = new HashMap<>(accounts);
        held.put(account.userId(), account.mode());
        return held;
    }

    private static Admission refused(LockRequest request, String reason) {
        return new Admission.Refused(request + " refused: " + reason);
    }

    static <P> P acquire(LockRequest request, Function<Witness, P> statement) {
        Binding binding = Binding.current();
        return switch (binding.state.admit(request)) {
            case Admission.Admitted(LockOrder next) ->
                    binding.advance(next, statement.apply(new Witness(request, binding)));
            case Admission.AlreadyHeld held -> statement.apply(new Witness(request, binding));
            case Admission.Refused(String reason) -> throw new IllegalStateException(reason);
        };
    }

    final class Witness {

        private final LockRequest request;

        private final Binding binding;

        private Witness(LockRequest request, Binding binding) {
            this.request = request;
            this.binding = binding;
        }

        public LockRequest.Account account(long userId, Mode atLeast) {
            if (!(request instanceof LockRequest.Account account) || account.userId() != userId
                    || (account.mode() == Mode.SHARED && atLeast == Mode.EXCLUSIVE)) {
                throw new IllegalStateException(this + " does not witness " + new LockRequest.Account(userId, atLeast));
            }
            return account;
        }

        public LockRequest.Planner planner(UUID id) {
            if (!(request instanceof LockRequest.Planner planner) || !planner.id().equals(id)) {
                throw new IllegalStateException(this + " does not witness " + new LockRequest.Planner(id));
            }
            return planner;
        }

        public LockRequest.PlannersOf plannersOf(long userId) {
            if (!(request instanceof LockRequest.PlannersOf all) || all.userId() != userId) {
                throw new IllegalStateException(this + " does not witness " + new LockRequest.PlannersOf(userId));
            }
            return all;
        }

        public Binding binding() {
            return binding;
        }

        @Override
        public String toString() {
            return "Witness[" + request + "]";
        }
    }

    final class Binding implements TransactionSynchronization {

        @MutableState
        private LockOrder state;

        private Binding(LockOrder state) {
            this.state = state;
        }

        private static Binding current() {
            if (!TransactionSynchronizationManager.isActualTransactionActive()
                    || !TransactionSynchronizationManager.isSynchronizationActive()) {
                return new Binding(new Outside());
            }
            Object bound = TransactionSynchronizationManager.getResource(Binding.class);
            if (bound instanceof Binding binding) {
                return binding;
            }
            Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
            if (isolation == null || (isolation != TransactionDefinition.ISOLATION_READ_COMMITTED
                    && isolation != TransactionDefinition.ISOLATION_SERIALIZABLE)) {
                return new Binding(new Unisolated(isolation == null ? "the DEFAULT" : "level " + isolation));
            }
            Binding begun = new Binding(new Begun());
            TransactionSynchronizationManager.bindResource(Binding.class, begun);
            TransactionSynchronizationManager.registerSynchronization(begun);
            return begun;
        }

        private <P> P advance(LockOrder next, P proof) {
            state = next;
            return proof;
        }

        public <T> T live(T fact) {
            if (TransactionSynchronizationManager.getResource(Binding.class) != this || state instanceof Completed) {
                throw new IllegalStateException("a lock proof was read outside the transaction that took its lock");
            }
            return fact;
        }

        @Override
        public void suspend() {
            TransactionSynchronizationManager.unbindResource(Binding.class);
        }

        @Override
        public void resume() {
            TransactionSynchronizationManager.bindResource(Binding.class, this);
        }

        @Override
        public void beforeCompletion() {
            state = new Completed();
        }

        @Override
        public void afterCompletion(int status) {
            TransactionSynchronizationManager.unbindResourceIfPossible(Binding.class);
        }
    }
}
