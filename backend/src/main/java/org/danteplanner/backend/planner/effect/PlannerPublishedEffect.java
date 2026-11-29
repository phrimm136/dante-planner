package org.danteplanner.backend.planner.effect;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.notification.api.Notifications;
import org.danteplanner.backend.planner.dto.PlannerPublishedPayload;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PublishedPlannerRow;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.shared.outbox.entity.DomainEvent;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.service.DomainEffectHandler;
import org.danteplanner.backend.shared.outbox.service.DomainEventPayloadReader;
import org.danteplanner.backend.shared.outbox.service.EffectPushQueue;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class PlannerPublishedEffect implements DomainEffectHandler {

    private final PlannerRepository plannerRepository;
    private final Notifications notifications;
    private final DomainEventPayloadReader payloads;

    @Override
    public DomainEventType type() {
        return DomainEventType.PLANNER_PUBLISHED;
    }

    @Override
    public void applyEffect(DomainEvent event, EffectPushQueue pushes) {
        switch (Option.from(plannerRepository.findPublishedAggregate(event.getAggregateId()))) {
            case Option.None<PublishedPlannerRow>() ->
                    log.info("Planner {} is no longer published; its publication goes unannounced",
                            event.getAggregateId());
            case Option.Some<PublishedPlannerRow>(PublishedPlannerRow found) -> {
                StoredPlanner planner = found.planner();
                long authorId = payloads.requireId(event, "authorId");
                notifications.notifyPlannerPublished(authorId, planner.id(), planner.content().title());
                FreshnessDeclarations.declare(new FreshnessScope.Global());
                pushes.broadcast(authorId, SseEventType.NOTIFY_PUBLISHED,
                        PlannerPublishedPayload.from(planner, found.author()));
            }
        }
    }
}
