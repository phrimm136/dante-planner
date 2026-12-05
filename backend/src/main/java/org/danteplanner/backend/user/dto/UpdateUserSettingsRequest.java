package org.danteplanner.backend.user.dto;

import org.jspecify.annotations.Nullable;

import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.user.dto.SettingsChange.Assignment;

public record UpdateUserSettingsRequest(
    @Nullable Boolean syncEnabled,
    @Nullable Boolean notifyComments,
    @Nullable Boolean notifyRecommendations,
    @Nullable Boolean notifyNewPublications
) {

    public SettingsChange change() {
        return new SettingsChange(Assignment.of(syncEnabled), settingOf(notifyComments),
                settingOf(notifyRecommendations), settingOf(notifyNewPublications));
    }

    private static Assignment<NotificationSetting> settingOf(@Nullable Boolean enabled) {
        if (enabled == null) {
            return new Assignment.Keep<>();
        }
        return new Assignment.Assign<>(enabled ? NotificationSetting.ON : NotificationSetting.OFF);
    }
}
