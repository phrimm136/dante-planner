package org.danteplanner.backend.shared.lock;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import org.danteplanner.backend.shared.MutableState;
import org.danteplanner.backend.shared.failure.Option;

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
            case LockRequest.Planner planner -> new Admission.Admitted(new After(planner));
            case LockRequest.Account account -> switch (last) {
                case LockRequest.Planner planner -> refused(request, "an account after " + planner);
                case LockRequest.Account held -> nextAccount(held, account);
            };
        };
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

    static <P> P acquire(LockRequest request, Supplier<P> statement, Function<Object, P> heldProof) {
        Binding binding = Binding.current();
        return switch (binding.state.admit(request)) {
            case Admission.Admitted(LockOrder next) -> binding.record(next, statement.get());
            case Admission.AlreadyHeld held -> heldProof.apply(binding.lastProof.orElseThrow(
                    () -> new IllegalStateException(request + " is held but no proof was recorded")));
            case Admission.Refused(String reason) -> throw new IllegalStateException(reason);
        };
    }

    final class Binding implements TransactionSynchronization {

        @MutableState
        private LockOrder state;

        @MutableState
        private Option<Object> lastProof = new Option.None<>();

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

        private <P> P record(LockOrder next, P proof) {
            state = next;
            lastProof = new Option.Some<>(proof);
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
