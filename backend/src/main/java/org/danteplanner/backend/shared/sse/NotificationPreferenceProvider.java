package org.danteplanner.backend.shared.sse;

import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.shared.entity.SseEventType;

public interface NotificationPreferenceProvider {

    Preferences preferencesOf(Long userId);

    record Preferences(
            NotificationSetting notifyComments,
            NotificationSetting notifyRecommendations,
            NotificationSetting notifyNewPublications
    ) {

        public boolean allows(SseEventType type) {
            return switch (type) {
                case NOTIFY_COMMENT -> notifyComments == NotificationSetting.ON;
                case NOTIFY_RECOMMENDED -> notifyRecommendations == NotificationSetting.ON;
                case NOTIFY_PUBLISHED -> notifyNewPublications == NotificationSetting.ON;
                case COMMENT_ADDED, ACCOUNT_SUSPENDED -> true;
            };
        }
    }
}
