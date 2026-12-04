package org.danteplanner.backend.user.api;

import java.time.Instant;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.failure.Parsed;
import org.jspecify.annotations.Nullable;

@Parsed
public record HeldAccount(long userId, UserRole role, Option<Instant> bannedAt, Option<Instant> timeoutUntil) {

    public static HeldAccount of(long userId, UserRole role, @Nullable Instant bannedAt,
            @Nullable Instant timeoutUntil) {
        return new HeldAccount(userId, role, Option.fromNullable(bannedAt), Option.fromNullable(timeoutUntil));
    }

    static HeldAccount narrowed(OwnedAccount owned) {
        return new HeldAccount(owned.userId(), owned.role(), owned.bannedAt(), owned.timeoutUntil());
    }
}
