package org.danteplanner.backend.shared.outbox.service;

import lombok.RequiredArgsConstructor;
import org.danteplanner.backend.shared.failure.WriteOutcome;
import org.danteplanner.backend.shared.freshness.DispatchStamp;
import org.danteplanner.backend.shared.outbox.repository.DomainEventRepository;
import org.danteplanner.backend.shared.sse.SsePublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;

@Service
@RequiredArgsConstructor
public class DomainEventClaim {

    private final DomainEventRepository events;
    private final DomainEffectRegistry effectRegistry;
    private final SsePublisher ssePublisher;
    private final DispatchStamp stamp;
    private final Clock clock;

    @Transactional
    public void claimAndApply(long eventId) {
        switch (WriteOutcome.of(events.claim(eventId, clock.instant()))) {
            case APPLIED -> applyEffectOf(eventId);
            case NOTHING -> { }
        }
    }

    private void applyEffectOf(long eventId) {
        EffectPushQueue pushes = new EffectPushQueue(ssePublisher);
        effectRegistry.applyEffectFor(events.findById(eventId).orElseThrow(), pushes);
        TransactionSynchronizationManager.registerSynchronization(
                new EffectPushSynchronization(stamp, pushes));
    }
}
