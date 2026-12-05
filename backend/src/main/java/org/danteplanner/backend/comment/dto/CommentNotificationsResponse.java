package org.danteplanner.backend.comment.dto;

import org.danteplanner.backend.shared.dto.NotificationSetting;

public record CommentNotificationsResponse(
    boolean authorNotificationsEnabled
) {

    public static CommentNotificationsResponse of(NotificationSetting setting) {
        return new CommentNotificationsResponse(setting == NotificationSetting.ON);
    }
}
