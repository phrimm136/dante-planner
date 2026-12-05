package org.danteplanner.backend.user.api;

import org.danteplanner.backend.shared.failure.CommandOutcome;

public sealed interface HoldOutcome extends CommandOutcome {

    record Held(HeldAccount account) implements HoldOutcome {
    }

    record Inactive() implements HoldOutcome {
    }
}
