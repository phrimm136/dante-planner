package org.danteplanner.backend.user.api;

import java.util.Objects;

import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.shared.lock.LockOrder.Binding;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;

@Parsed
public final class PurgeableAccount {

    private final Binding binding;

    private final long userId;

    private PurgeableAccount(Binding binding, long userId) {
        this.binding = binding;
        this.userId = userId;
    }

    public static PurgeableAccount of(Witness witness, long userId) {
        return new PurgeableAccount(witness.binding(), witness.account(userId, Mode.EXCLUSIVE).userId());
    }

    public long userId() {
        return binding.live(userId);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof PurgeableAccount purgeable && purgeable.binding == binding
                && purgeable.userId == userId;
    }

    @Override
    public int hashCode() {
        return Objects.hash(System.identityHashCode(binding), userId);
    }

    @Override
    public String toString() {
        return "PurgeableAccount[userId=" + userId + "]";
    }
}
