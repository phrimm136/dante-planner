package org.danteplanner.backend.user.api;

import java.util.function.Supplier;

import org.danteplanner.backend.shared.failure.CommandOutcome;

public sealed interface OwnOutcome extends CommandOutcome {

    record Owned(OwnedAccount account) implements OwnOutcome {
    }

    record Inactive() implements OwnOutcome {
    }

    default <X extends Throwable> OwnedAccount orElseThrow(Supplier<? extends X> inactive) throws X {
        return switch (this) {
            case Owned(OwnedAccount account) -> account;
            case Inactive none -> throw inactive.get();
        };
    }
}
