package org.danteplanner.backend.user.api;

import org.danteplanner.backend.shared.failure.CommandOutcome;

public sealed interface PurgeableOutcome extends CommandOutcome {

    record Purgeable(PurgeableAccount account) implements PurgeableOutcome {
    }

    record NotPurgeable() implements PurgeableOutcome {
    }
}
