package org.danteplanner.backend.user.api;

import java.time.Instant;
import java.util.Objects;

import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.shared.lock.LockOrder.Binding;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;

@Parsed
public final class DeactivatedAccount {

    private final Binding binding;

    private final long userId;

    private final Instant purgeAt;

    private DeactivatedAccount(Binding binding, long userId, Instant purgeAt) {
        this.binding = binding;
        this.userId = userId;
        this.purgeAt = purgeAt;
    }

    public static DeactivatedAccount of(Witness witness, long userId, Instant purgeAt) {
        return new DeactivatedAccount(witness.binding(), witness.account(userId, Mode.EXCLUSIVE).userId(), purgeAt);
    }

    public long userId() {
        return binding.live(userId);
    }

    public Instant purgeAt() {
        return binding.live(purgeAt);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DeactivatedAccount deactivated && deactivated.binding == binding
                && deactivated.userId == userId && deactivated.purgeAt.equals(purgeAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(System.identityHashCode(binding), userId, purgeAt);
    }

    @Override
    public String toString() {
        return "DeactivatedAccount[userId=" + userId + ", purgeAt=" + purgeAt + "]";
    }
}
