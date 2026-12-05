package org.danteplanner.backend.shared.restriction;

import java.time.Instant;

import org.danteplanner.backend.shared.failure.Option;
import org.jspecify.annotations.Nullable;

public sealed interface Restriction {

    record Active() implements Restriction {
    }

    sealed interface Imposed extends Restriction permits Banned, TimedOut {
    }

    record Banned(Instant at) implements Imposed {
    }

    record TimedOut(Instant until) implements Imposed {
    }

    static Restriction of(@Nullable Instant bannedAt, @Nullable Instant timeoutUntil, Instant now) {
        return ofFacts(Option.fromNullable(bannedAt), Option.fromNullable(timeoutUntil), now);
    }

    static Restriction ofFacts(Option<Instant> bannedAt, Option<Instant> timeoutUntil, Instant now) {
        return switch (bannedAt) {
            case Option.Some<Instant>(Instant at) -> new Banned(at);
            case Option.None<Instant> notBanned -> switch (timeoutUntil.filter(now::isBefore)) {
                case Option.Some<Instant>(Instant until) -> new TimedOut(until);
                case Option.None<Instant> notTimedOut -> new Active();
            };
        };
    }
}
