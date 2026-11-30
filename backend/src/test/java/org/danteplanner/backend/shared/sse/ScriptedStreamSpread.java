package org.danteplanner.backend.shared.sse;

import java.time.Duration;
import java.util.Iterator;
import java.util.List;

final class ScriptedStreamSpread implements StreamSpread {

    private final Duration lifetime;
    private final Iterator<Duration> drainRetries;

    ScriptedStreamSpread(Duration lifetime, List<Duration> drainRetries) {
        this.lifetime = lifetime;
        this.drainRetries = List.copyOf(drainRetries).iterator();
    }

    static ScriptedStreamSpread lasting(Duration lifetime) {
        return new ScriptedStreamSpread(lifetime, List.of());
    }

    @Override
    public Duration lifetime() {
        return lifetime;
    }

    @Override
    public synchronized Duration drainRetry() {
        if (!drainRetries.hasNext()) {
            throw new IllegalStateException("the script holds no further drain retry");
        }
        return drainRetries.next();
    }
}
