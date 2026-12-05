package org.danteplanner.backend.user.api;

import org.danteplanner.backend.shared.failure.CommandOutcome;

public sealed interface AnyLifeOutcome extends CommandOutcome {

    record Live(OwnedAccount account) implements AnyLifeOutcome {
    }

    record Deactivated(DeactivatedAccount account) implements AnyLifeOutcome {
    }
}
