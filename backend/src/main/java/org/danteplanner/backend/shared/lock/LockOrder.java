package org.danteplanner.backend.shared.lock;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;
import java.util.function.Function;

import org.danteplanner.backend.shared.MutableState;

public sealed interface LockOrder {

    record Outside() implements LockOrder {
    }

    record Begun() implements LockOrder {
    }

    record After(LockRequest last) implements LockOrder {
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
            case Begun begun -> new Admission.Admitted(new After(request));
            case After(LockRequest last) -> after(last, request);
        };
    }

    private static Admission after(LockRequest last, LockRequest request) {
        return switch (request) {
            case LockRequest.Planner planner -> switch (last) {
                case LockRequest.Account account -> new Admission.Admitted(new After(planner));
                case LockRequest.Planner held -> nextPlanner(held, planner);
            };
            case LockRequest.Account account -> switch (last) {
                case LockRequest.Planner planner -> refused(request, "an account after " + planner);
                case LockRequest.Account held -> nextAccount(held, account);
            };
        };
    }

    private static Admission nextPlanner(LockRequest.Planner held, LockRequest.Planner requested) {
        return compareStoredKeys(requested.id(), held.id()) < 0
                ? refused(requested, "a lower planner id after " + held)
                : new Admission.Admitted(new After(requested));
    }

    static int compareStoredKeys(UUID left, UUID right) {
        int high = Long.compareUnsigned(left.getMostSignificantBits(), right.getMostSignificantBits());
        return high != 0
                ? high
                : Long.compareUnsigned(left.getLeastSignificantBits(), right.getLeastSignificantBits());
    }

    private static Admission nextAccount(LockRequest.Account held, LockRequest.Account requested) {
        if (requested.userId() > held.userId()) {
            return new Admission.Admitted(new After(requested));
        }
        if (requested.userId() < held.userId()) {
            return refused(requested, "a lower account id after " + held);
        }
        return held.mode() == Mode.SHARED && requested.mode() == Mode.EXCLUSIVE
                ? refused(requested, "an upgrade of " + held)
                : new Admission.AlreadyHeld();
    }

    private static Admission refused(LockRequest request, String reason) {
        return new Admission.Refused(request + " refused: " + reason);
    }

    static <P> P acquire(LockRequest request, Function<Witness, P> statement) {
        Binding binding = Binding.current();
        return switch (binding.state.admit(request)) {
            case Admission.Admitted(LockOrder next) -> binding.advance(next, statement.apply(new Witness(request)));
            case Admission.AlreadyHeld held -> statement.apply(new Witness(request));
            case Admission.Refused(String reason) -> throw new IllegalStateException(reason);
        };
    }

    final class Witness {

        private final LockRequest request;

        private Witness(LockRequest request) {
            this.request = request;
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

        @Override
        public boolean equals(Object other) {
            return other instanceof Witness witness && witness.request.equals(request);
        }

        @Override
        public int hashCode() {
            return request.hashCode();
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
            Binding begun = new Binding(new Begun());
            TransactionSynchronizationManager.bindResource(Binding.class, begun);
            TransactionSynchronizationManager.registerSynchronization(begun);
            return begun;
        }

        private <P> P advance(LockOrder next, P proof) {
            state = next;
            return proof;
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
        public void afterCompletion(int status) {
            TransactionSynchronizationManager.unbindResourceIfPossible(Binding.class);
        }
    }
}
