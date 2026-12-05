package org.danteplanner.backend.user.api;

import java.time.Instant;
import java.util.Objects;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.shared.lock.LockOrder.Binding;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;
import org.jspecify.annotations.Nullable;

@Parsed
public final class OwnedAccount {

    private final Binding binding;

    private final long userId;

    private final UserRole role;

    private final Option<Instant> bannedAt;

    private final Option<Instant> timeoutUntil;

    private OwnedAccount(Binding binding, long userId, UserRole role, Option<Instant> bannedAt,
            Option<Instant> timeoutUntil) {
        this.binding = binding;
        this.userId = userId;
        this.role = role;
        this.bannedAt = bannedAt;
        this.timeoutUntil = timeoutUntil;
    }

    public static OwnedAccount of(Witness witness, long userId, UserRole role, @Nullable Instant bannedAt,
            @Nullable Instant timeoutUntil) {
        return new OwnedAccount(witness.binding(), witness.account(userId, Mode.EXCLUSIVE).userId(), role,
                Option.fromNullable(bannedAt), Option.fromNullable(timeoutUntil));
    }

    public HeldAccount asHeld() {
        return HeldAccount.narrowed(this);
    }

    Binding binding() {
        return binding;
    }

    public long userId() {
        return binding.live(userId);
    }

    public UserRole role() {
        return binding.live(role);
    }

    public Option<Instant> bannedAt() {
        return binding.live(bannedAt);
    }

    public Option<Instant> timeoutUntil() {
        return binding.live(timeoutUntil);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof OwnedAccount owned && owned.binding == binding && owned.userId == userId
                && owned.role == role && owned.bannedAt.equals(bannedAt) && owned.timeoutUntil.equals(timeoutUntil);
    }

    @Override
    public int hashCode() {
        return Objects.hash(System.identityHashCode(binding), userId, role, bannedAt, timeoutUntil);
    }

    @Override
    public String toString() {
        return "OwnedAccount[userId=" + userId + ", role=" + role + ", bannedAt=" + bannedAt
                + ", timeoutUntil=" + timeoutUntil + "]";
    }
}
