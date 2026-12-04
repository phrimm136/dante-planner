package org.danteplanner.backend.shared.sse;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The fan-out envelopes a pod acts on itself and never writes to an emitter.
 */
public enum ServerEventType {
    SETTINGS_INVALIDATED("settings:invalidated"),
    SESSION_ENDED("session:ended");

    private final String value;

    ServerEventType(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }

    private static final Map<String, ServerEventType> BY_VALUE = Arrays.stream(values())
            .collect(Collectors.toUnmodifiableMap(ServerEventType::getValue, Function.identity()));

    static Map<String, ServerEventType> byValue() {
        return BY_VALUE;
    }
}
