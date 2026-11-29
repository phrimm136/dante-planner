package org.danteplanner.backend.shared.sse;

import org.danteplanner.backend.shared.dto.NotificationSetting;

public interface NotificationPreferenceProvider {

    Preferences preferencesOf(Long userId);

    record Preferences(
            NotificationSetting notifyComments,
            NotificationSetting notifyRecommendations,
            NotificationSetting notifyNewPublications
    ) {
    }
}
