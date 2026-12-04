package org.danteplanner.backend.shared.ratelimit;

import java.time.Duration;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.danteplanner.backend.shared.MutableState;

final class RefusedSubjects {

    static final String REFUSED_SUBJECTS_GAUGE = "rate_limit.refused_subjects";
    static final Duration WINDOW = Duration.ofMinutes(5);
    static final int MAXIMUM_SUBJECTS = 10_000;

    @MutableState
    private final Cache<Subject, Boolean> refused;

    RefusedSubjects(MeterRegistry meterRegistry, Ticker ticker) {
        this.refused = Caffeine.newBuilder()
                .expireAfterWrite(WINDOW)
                .maximumSize(MAXIMUM_SUBJECTS)
                .ticker(ticker)
                .build();
        Gauge.builder(REFUSED_SUBJECTS_GAUGE, this, RefusedSubjects::distinctWithinWindow)
                .strongReference(true)
                .register(meterRegistry);
    }

    void record(ChargeKey key) {
        refused.put(subjectOf(key), Boolean.TRUE);
    }

    int distinctWithinWindow() {
        refused.cleanUp();
        return Math.toIntExact(refused.estimatedSize());
    }

    private sealed interface Subject {

        record User(long userId) implements Subject {
        }

        record Client(String identifier) implements Subject {
        }
    }

    private static Subject subjectOf(ChargeKey key) {
        return switch (key) {
            case ChargeKey.User user -> new Subject.User(user.userId());
            case ChargeKey.Client client -> new Subject.Client(client.identifier());
        };
    }
}
