package org.danteplanner.backend.shared.sse;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.shared.sse.NotificationPreferenceProvider.Preferences;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.shared.dto.NotificationSetting.OFF;
import static org.danteplanner.backend.shared.dto.NotificationSetting.ON;

class NotificationPreferencesTest {

    private static final Map<SseEventType, Function<NotificationSetting, Preferences>> GATED = Map.of(
            SseEventType.NOTIFY_COMMENT, own -> new Preferences(own, opposite(own), opposite(own)),
            SseEventType.NOTIFY_RECOMMENDED, own -> new Preferences(opposite(own), own, opposite(own)),
            SseEventType.NOTIFY_PUBLISHED, own -> new Preferences(opposite(own), opposite(own), own));

    private static final Set<SseEventType> UNGATED = Set.of(SseEventType.COMMENT_ADDED, SseEventType.ACCOUNT_SUSPENDED);

    private static final Preferences EVERY_SETTING_OFF = new Preferences(OFF, OFF, OFF);

    @Test
    void eventTypes_WhenListed_AreEachGatedOrUngated() {
        Set<SseEventType> classified = Stream.concat(GATED.keySet().stream(), UNGATED.stream())
                .collect(Collectors.toSet());

        assertThat(SseEventType.values()).containsExactlyInAnyOrderElementsOf(classified);
        assertThat(GATED.keySet()).doesNotContainAnyElementsOf(UNGATED);
    }

    @ParameterizedTest
    @MethodSource("gatedTypes")
    void allows_WhenOnlyTheTypesOwnSettingIsOn_AllowsIt(SseEventType type) {
        assertThat(GATED.get(type).apply(ON).allows(type)).isTrue();
    }

    @ParameterizedTest
    @MethodSource("gatedTypes")
    void allows_WhenEverySettingButTheTypesOwnIsOn_RefusesIt(SseEventType type) {
        assertThat(GATED.get(type).apply(OFF).allows(type)).isFalse();
    }

    @ParameterizedTest
    @MethodSource("ungatedTypes")
    void allows_WhenEverySettingIsOffAndTheTypeIsUngated_AllowsIt(SseEventType type) {
        assertThat(EVERY_SETTING_OFF.allows(type)).isTrue();
    }

    static Stream<SseEventType> gatedTypes() {
        return Stream.of(SseEventType.values()).filter(GATED::containsKey);
    }

    static Stream<SseEventType> ungatedTypes() {
        return Stream.of(SseEventType.values()).filter(UNGATED::contains);
    }

    private static NotificationSetting opposite(NotificationSetting setting) {
        return switch (setting) {
            case ON -> OFF;
            case OFF -> ON;
        };
    }
}
