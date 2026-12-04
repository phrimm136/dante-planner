package org.danteplanner.backend.user.api;

import java.time.Instant;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;
import org.jspecify.annotations.Nullable;

@Parsed
public record HeldAccount(long userId, UserRole role, Option<Instant> bannedAt, Option<Instant> timeoutUntil,
        Witness witness) {

    public HeldAccount {
        userId = witness.account(userId, Mode.SHARED).userId();
    }

    public static HeldAccount of(Witness witness, long userId, UserRole role, @Nullable Instant bannedAt,
            @Nullable Instant timeoutUntil) {
        return new HeldAccount(userId, role, Option.fromNullable(bannedAt), Option.fromNullable(timeoutUntil),
                witness);
    }

    static HeldAccount narrowed(OwnedAccount owned) {
        return new HeldAccount(owned.userId(), owned.role(), owned.bannedAt(), owned.timeoutUntil(), owned.witness());
    }
}
