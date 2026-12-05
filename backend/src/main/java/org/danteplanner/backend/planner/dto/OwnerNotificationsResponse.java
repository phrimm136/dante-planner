package org.danteplanner.backend.planner.dto;

import org.danteplanner.backend.shared.dto.NotificationSetting;

public record OwnerNotificationsResponse(
    boolean ownerNotificationsEnabled
) {

    public static OwnerNotificationsResponse of(NotificationSetting setting) {
        return new OwnerNotificationsResponse(setting == NotificationSetting.ON);
    }
}
