package org.danteplanner.backend.shared.failure;

import org.jspecify.annotations.Nullable;

public sealed interface Assignment<T> {

    record Keep<T>() implements Assignment<T> {
    }

    record Assign<T>(T value) implements Assignment<T> {
    }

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
