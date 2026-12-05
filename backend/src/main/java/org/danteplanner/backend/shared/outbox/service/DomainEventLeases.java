package org.danteplanner.backend.shared.outbox.service;

import org.danteplanner.backend.shared.failure.CommandOutcome;
import org.danteplanner.backend.shared.failure.WriteOutcome;
import org.danteplanner.backend.shared.outbox.config.OutboxConstants;
import org.danteplanner.backend.shared.outbox.repository.DomainEventRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Service
public class DomainEventLeases {

    private final DomainEventRepository events;
    private final Clock clock;
    private final Duration leaseDuration;

    public DomainEventLeases(
            DomainEventRepository events,
            Clock clock,
            @Value("${outbox.dispatch.lease}") Duration leaseDuration) {
        this.events = events;
        this.clock = clock;
        this.leaseDuration = leaseDuration;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public LeaseOutcome take(long eventId) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant until = now.plus(leaseDuration);
        return switch (WriteOutcome.of(
                events.tryLease(eventId, now, until, OutboxConstants.DISPATCH_ATTEMPT_CAP))) {
            case APPLIED -> new LeaseOutcome.Taken(
                    Attempt.parse(events.attemptsOf(eventId).orElseThrow(), OutboxConstants.DISPATCH_ATTEMPT_CAP), until);
            case NOTHING -> new LeaseOutcome.Refused();
        };
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void release(long eventId, LeaseOutcome.Taken lease) {
        events.releaseLease(eventId, lease.leasedUntil());
    }

    public sealed interface Attempt {

        record Spare(int n) implements Attempt { }

        record Last(int n) implements Attempt { }

        static Attempt parse(int attempts, int cap) {
            if (attempts > cap) {
                throw new IllegalStateException("attempt " + attempts + " is past the cap of " + cap);
            }
            return attempts == cap ? new Last(attempts) : new Spare(attempts);
        }
    }

    public sealed interface LeaseOutcome extends CommandOutcome {

        record Taken(Attempt attempt, Instant leasedUntil) implements LeaseOutcome { }

        record Refused() implements LeaseOutcome { }
    }
}
