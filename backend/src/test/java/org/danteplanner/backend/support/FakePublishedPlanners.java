package org.danteplanner.backend.support;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.danteplanner.backend.planner.api.PlannerNotificationTarget;
import org.danteplanner.backend.planner.api.PublishedPlanners;
import org.danteplanner.backend.planner.api.Visibility;
import org.danteplanner.backend.shared.failure.Option;

public class FakePublishedPlanners implements PublishedPlanners {

    private final Map<UUID, PlannerNotificationTarget> targets = new HashMap<>();
    private final Set<UUID> published = new HashSet<>();

    public void add(PlannerNotificationTarget target, boolean isPublished) {
        targets.put(target.plannerId(), target);
        if (isPublished) {
            published.add(target.plannerId());
        } else {
            published.remove(target.plannerId());
        }
    }

    @Override
    public Visibility visibilityOf(UUID plannerId) {
        return published.contains(plannerId) ? Visibility.SHOWN : Visibility.HIDDEN;
    }

    @Override
    public Option<PlannerNotificationTarget> notificationTargetOf(UUID plannerId) {
        return Option.fromNullable(targets.get(plannerId));
    }
}
