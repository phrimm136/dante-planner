package org.danteplanner.backend.planner.effect;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.notification.api.NotificationOutcome;
import org.danteplanner.backend.notification.api.Notifications;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.service.PlannerCatalogService;
import org.danteplanner.backend.planner.repository.PublishedPlannerRow;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.outbox.entity.DomainEvent;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.service.DomainEffectHandler;
import org.danteplanner.backend.shared.outbox.service.DomainEventPayloadReader;
import org.danteplanner.backend.shared.outbox.service.EffectPushQueue;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class PlannerRecommendedEffect implements DomainEffectHandler {

    private final PlannerRepository plannerRepository;
    private final PlannerCatalogService catalogService;
    private final Notifications notifications;
    private final DomainEventPayloadReader payloads;

    @Override
    public DomainEventType type() {
        return DomainEventType.PLANNER_RECOMMENDED;
    }

    @Override
    public void applyEffect(DomainEvent event, EffectPushQueue pushes) {
        catalogService.refreshRecommendedAfterVote(event.getAggregateId());
        switch (Option.from(plannerRepository.findPublishedAggregate(event.getAggregateId()))) {
            case Option.None<PublishedPlannerRow>() ->
                    log.info("Planner {} is no longer published; its recommendation goes unannounced",
                            event.getAggregateId());
            case Option.Some<PublishedPlannerRow>(PublishedPlannerRow found) -> {
                StoredPlanner planner = found.planner();
                long ownerId = payloads.requireId(event, "ownerId");
                switch (notifications.notifyPlannerRecommended(planner.id(), planner.content().title(), ownerId)) {
                    case NotificationOutcome.Delivered delivered -> pushes.userEvent(delivered.userId(),
                            SseEventType.NOTIFY_RECOMMENDED, delivered.payload().id(), delivered.payload());
                    case NotificationOutcome.Suppressed suppressed -> { }
                }
            }
        }
    }
}
