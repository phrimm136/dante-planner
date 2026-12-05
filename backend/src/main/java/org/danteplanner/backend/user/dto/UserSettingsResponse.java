package org.danteplanner.backend.user.dto;

import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.user.dto.SettingsChange.Assignment;
import org.danteplanner.backend.user.entity.UserSettings;

public record UserSettingsResponse(
    boolean syncEnabled,
    boolean syncChoiceMade,
    boolean notifyComments,
    boolean notifyRecommendations,
    boolean notifyNewPublications
) {
    public static UserSettingsResponse fromEntity(UserSettings settings) {
        return new UserSettingsResponse(
            settings.isSyncEnabled(),
            settings.isSyncChoiceMade(),
            settings.getNotifyComments() == NotificationSetting.ON,
            settings.getNotifyRecommendations() == NotificationSetting.ON,
            settings.getNotifyNewPublications() == NotificationSetting.ON
        );
    }

    public static UserSettingsResponse afterUpdate(UserSettings read, SettingsChange change) {
        return new UserSettingsResponse(
            change.syncEnabled().over(read.isSyncEnabled()),
            read.isSyncChoiceMade() || change.syncEnabled() instanceof Assignment.Assign<Boolean>,
            change.notifyComments().over(read.getNotifyComments()) == NotificationSetting.ON,
            change.notifyRecommendations().over(read.getNotifyRecommendations()) == NotificationSetting.ON,
            change.notifyNewPublications().over(read.getNotifyNewPublications()) == NotificationSetting.ON
        );
    }
}
