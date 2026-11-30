package org.danteplanner.backend.shared.sse;

import org.danteplanner.backend.shared.MutableState;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Random;
import java.util.random.RandomGenerator;

@Component
public final class UniformStreamSpread implements StreamSpread {

    @MutableState
    private final RandomGenerator generator;

    public UniformStreamSpread() {
        this(new Random());
    }

    UniformStreamSpread(RandomGenerator generator) {
        this.generator = generator;
    }

    @Override
    public Duration lifetime() {
        return between(SseConstants.STREAM_LIFETIME_MIN, SseConstants.STREAM_LIFETIME_MAX);
    }

    @Override
    public Duration drainRetry() {
        return between(Duration.ZERO, SseConstants.DRAIN_RETRY_MAX);
    }

    private Duration between(Duration lowest, Duration highest) {
        return Duration.ofMillis(generator.nextLong(lowest.toMillis(), highest.toMillis() + 1));
    }
}
