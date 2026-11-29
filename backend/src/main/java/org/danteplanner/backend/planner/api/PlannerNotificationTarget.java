package org.danteplanner.backend.planner.api;

import java.util.UUID;

import org.danteplanner.backend.shared.dto.NotificationSetting;

public record PlannerNotificationTarget(
    UUID plannerId,
    String title,
    Long ownerId,
    NotificationSetting ownerNotifications
) {
}
