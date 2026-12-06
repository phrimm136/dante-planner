package org.danteplanner.backend.user.dto;

import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.shared.failure.Assignment;

public record SettingsChange(
    Assignment<Boolean> syncEnabled,
    Assignment<NotificationSetting> notifyComments,
    Assignment<NotificationSetting> notifyRecommendations,
    Assignment<NotificationSetting> notifyNewPublications
) {
}
