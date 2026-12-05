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
public final class HeldAccount {

    private final Binding binding;

    private final long userId;

    private final UserRole role;

    private final Option<Instant> bannedAt;

    private final Option<Instant> timeoutUntil;

    private HeldAccount(Binding binding, long userId, UserRole role, Option<Instant> bannedAt,
            Option<Instant> timeoutUntil) {
        this.binding = binding;
        this.userId = userId;
        this.role = role;
        this.bannedAt = bannedAt;
        this.timeoutUntil = timeoutUntil;
    }

    public static HeldAccount of(Witness witness, long userId, UserRole role, @Nullable Instant bannedAt,
            @Nullable Instant timeoutUntil) {
        return new HeldAccount(witness.binding(), witness.account(userId, Mode.SHARED).userId(), role,
                Option.fromNullable(bannedAt), Option.fromNullable(timeoutUntil));
    }

    static HeldAccount narrowed(OwnedAccount owned) {
        return new HeldAccount(owned.binding(), owned.userId(), owned.role(), owned.bannedAt(), owned.timeoutUntil());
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
        return other instanceof HeldAccount held && held.binding == binding && held.userId == userId
                && held.role == role && held.bannedAt.equals(bannedAt) && held.timeoutUntil.equals(timeoutUntil);
    }

    @Override
    public int hashCode() {
        return Objects.hash(System.identityHashCode(binding), userId, role, bannedAt, timeoutUntil);
    }

    @Override
    public String toString() {
        return "HeldAccount[userId=" + userId + ", role=" + role + ", bannedAt=" + bannedAt
                + ", timeoutUntil=" + timeoutUntil + "]";
    }
}
