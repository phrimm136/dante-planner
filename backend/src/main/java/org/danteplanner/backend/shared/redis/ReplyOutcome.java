package org.danteplanner.backend.shared.redis;

import org.danteplanner.backend.shared.failure.CommandOutcome;

enum ReplyOutcome implements CommandOutcome {
    ANSWERED,
    SILENT
}
