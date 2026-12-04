package org.danteplanner.backend.user.api;

import java.time.Instant;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;
import org.jspecify.annotations.Nullable;

@Parsed
public record OwnedAccount(long userId, UserRole role, Option<Instant> bannedAt, Option<Instant> timeoutUntil,
        Witness witness) {

    public OwnedAccount {
        userId = witness.account(userId, Mode.EXCLUSIVE).userId();
    }

    public static OwnedAccount of(Witness witness, long userId, UserRole role, @Nullable Instant bannedAt,
            @Nullable Instant timeoutUntil) {
        return new OwnedAccount(userId, role, Option.fromNullable(bannedAt), Option.fromNullable(timeoutUntil),
                witness);
    }

    public HeldAccount asHeld() {
        return HeldAccount.narrowed(this);
    }
}
