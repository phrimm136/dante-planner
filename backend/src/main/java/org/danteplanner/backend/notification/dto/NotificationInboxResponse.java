package org.danteplanner.backend.notification.dto;

import java.util.List;

public record NotificationInboxResponse(
    List<NotificationResponse> notifications,
    int page,
    int size,
    long totalElements,
    int totalPages
) {

    public NotificationInboxResponse {
        notifications = List.copyOf(notifications);
    }
}
