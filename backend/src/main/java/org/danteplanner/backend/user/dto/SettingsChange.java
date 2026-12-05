package org.danteplanner.backend.user.dto;

import org.jspecify.annotations.Nullable;

import org.danteplanner.backend.shared.dto.NotificationSetting;

public record SettingsChange(
    Assignment<Boolean> syncEnabled,
    Assignment<NotificationSetting> notifyComments,
    Assignment<NotificationSetting> notifyRecommendations,
    Assignment<NotificationSetting> notifyNewPublications
) {

    public sealed interface Assignment<T> {
        record Keep<T>() implements Assignment<T> {}
        record Assign<T>(T value) implements Assignment<T> {}

        static <T> Assignment<T> of(@Nullable T requested) {
            return requested == null ? new Keep<>() : new Assign<>(requested);
        }

        default T over(T current) {
            return switch (this) {
                case Keep<T> _ -> current;
                case Assign<T>(T value) -> value;
            };
        }

        default @Nullable T bound() {
            return switch (this) {
                case Keep<T> _ -> null;
                case Assign<T>(T value) -> value;
            };
        }
    }
}
