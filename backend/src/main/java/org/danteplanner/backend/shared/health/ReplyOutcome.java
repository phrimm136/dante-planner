package org.danteplanner.backend.shared.health;

import org.danteplanner.backend.shared.failure.CommandOutcome;

public enum ReplyOutcome implements CommandOutcome {
    ANSWERED,
    SILENT
}
