package org.danteplanner.backend.planner.api;

import java.util.UUID;

import org.danteplanner.backend.shared.failure.Option;

public interface PublishedPlanners {

    Visibility visibilityOf(UUID plannerId);

    Option<PlannerNotificationTarget> notificationTargetOf(UUID plannerId);
}
