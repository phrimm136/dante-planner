package org.danteplanner.backend.shared.outbox.service;

import io.sentry.Sentry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.outbox.config.OutboxConstants;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.repository.DomainEventRepository;
import org.danteplanner.backend.shared.outbox.service.DomainEventLeases.Attempt;
import org.danteplanner.backend.shared.outbox.service.DomainEventLeases.LeaseOutcome;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class DomainEventDispatcher {

    private final DomainEventRepository events;
    private final DomainEventLeases leases;
    private final DomainEventClaim claim;
    private final Clock clock;

    public void dispatchDomainEvent(long eventId) {
        FreshnessDeclarations.declareNone("outbox bookkeeping");
        switch (leases.take(eventId)) {
            case LeaseOutcome.Taken taken -> dispatchUnder(eventId, taken);
            case LeaseOutcome.Refused refused -> { }
        }
    }

    private void dispatchUnder(long eventId, LeaseOutcome.Taken lease) {
        try {
            claim.claimAndApply(eventId);
        } catch (RuntimeException e) {
            alarmIfSpent(eventId, lease.attempt(), e);
            leases.release(eventId, lease);
            throw e;
        }
    }

    private void alarmIfSpent(long eventId, Attempt attempt, RuntimeException cause) {
        switch (attempt) {
            case Attempt.Spare spare -> { }
            case Attempt.Last last -> {
                log.error("Domain event {} spent its last dispatch attempt and will not be relayed again; "
                        + "its effect was never derived", eventId, cause);
                Sentry.captureException(cause);
            }
        }
    }

    @Transactional
    public List<Long> pendingEventIds(Instant cutoff, int batchSize) {
        return events.undispatchedIdsOlderThan(cutoff, OutboxConstants.DISPATCH_ATTEMPT_CAP,
                clock.instant(), DomainEventType.dispatchedNames(), batchSize);
    }
}
