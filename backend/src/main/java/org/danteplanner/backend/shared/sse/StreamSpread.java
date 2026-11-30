package org.danteplanner.backend.shared.sse;

import java.time.Duration;

public interface StreamSpread {

    Duration lifetime();

    Duration drainRetry();
}
