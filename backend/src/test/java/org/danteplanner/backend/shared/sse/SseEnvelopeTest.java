package org.danteplanner.backend.shared.sse;

import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.support.TestJsonMappers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SseEnvelopeTest {

    private static final UUID PLANNER = UUID.fromString("11111111-2222-4333-8444-555555555555");

    private static final String USER_EVENT = "{\"type\":\"notify:comment\",\"userId\":7,\"entityId\":\"n1\","
            + "\"payload\":{\"id\":\"n1\"}}";
    private static final String SETTINGS_INVALIDATION = "{\"type\":\"settings:invalidated\",\"userId\":7}";
    private static final String COMMENT_EVENT = "{\"type\":\"comment:added\","
            + "\"plannerId\":\"11111111-2222-4333-8444-555555555555\",\"entityId\":\"c1\",\"excludeUserId\":42,"
            + "\"payload\":{\"id\":\"c1\"}}";
    private static final String BROADCAST_EXCLUDING_A_USER = "{\"type\":\"notify:published\",\"excludeUserId\":42,"
            + "\"payload\":{\"plannerId\":\"p1\"}}";
    private static final String BROADCAST = "{\"type\":\"notify:published\",\"payload\":{\"plannerId\":\"p1\"}}";
    private static final String ACCOUNT_SUSPENDED = "{\"type\":\"account_suspended\",\"userId\":7,"
            + "\"payload\":{\"reason\":\"spam\"}}";

    private static final UUID DEVICE = UUID.fromString("22222222-3333-4444-8555-666666666666");
    private static final String SESSION_ENDED_ON_A_DEVICE = "{\"type\":\"session:ended\",\"userId\":7,"
            + "\"deviceId\":\"22222222-3333-4444-8555-666666666666\"}";
    private static final String SESSION_ENDED_EVERYWHERE = "{\"type\":\"session:ended\",\"userId\":7}";

    private final ObjectMapper objectMapper = TestJsonMappers.springDefaults().rebuild()
            .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    @Test
    void userEvent_WhenRoundTripped_MatchesThePreviousReleasesJson() {
        assertRoundTrip(new SseEnvelope.UserEvent(7L, SseEventType.NOTIFY_COMMENT, "n1",
                Map.of("id", "n1")), SseChannel.USER, USER_EVENT);
    }

    @Test
    void settingsInvalidation_WhenRoundTripped_MatchesThePreviousReleasesJson() {
        assertRoundTrip(new SseEnvelope.SettingsInvalidation(7L), SseChannel.USER, SETTINGS_INVALIDATION);
    }

    @Test
    void commentEvent_WhenRoundTripped_MatchesThePreviousReleasesJson() {
        assertRoundTrip(new SseEnvelope.CommentEvent(PLANNER, SseEventType.COMMENT_ADDED, "c1", new SseEnvelope.UserExclusion.User(42L),
                Map.of("id", "c1")), SseChannel.COMMENT, COMMENT_EVENT);
    }

    @Test
    void broadcastExcludingAUser_WhenRoundTripped_MatchesThePreviousReleasesJson() {
        assertRoundTrip(new SseEnvelope.Broadcast(new SseEnvelope.UserExclusion.User(42L),
                SseEventType.NOTIFY_PUBLISHED, Map.of("plannerId", "p1")), SseChannel.BROADCAST,
                BROADCAST_EXCLUDING_A_USER);
    }

    @Test
    void broadcast_WhenRoundTripped_MatchesThePreviousReleasesJson() {
        assertRoundTrip(new SseEnvelope.Broadcast(new SseEnvelope.UserExclusion.None(),
                SseEventType.NOTIFY_PUBLISHED, Map.of("plannerId", "p1")), SseChannel.BROADCAST, BROADCAST);
    }

    @Test
    void accountSuspended_WhenRoundTripped_MatchesThePreviousReleasesJson() {
        assertRoundTrip(new SseEnvelope.AccountSuspended(7L, Map.of("reason", "spam")), SseChannel.USER,
                ACCOUNT_SUSPENDED);
    }

    @Test
    void sessionEnded_WhenScopedToADevice_RoundTripsThroughTheWire() {
        assertRoundTrip(new SseEnvelope.SessionEnded(7L, new SseEnvelope.Scope.Device(DEVICE)), SseChannel.USER,
                SESSION_ENDED_ON_A_DEVICE);
    }

    @Test
    void sessionEnded_WhenScopedToEveryDevice_RoundTripsThroughTheWire() {
        assertRoundTrip(new SseEnvelope.SessionEnded(7L, new SseEnvelope.Scope.EveryDevice()), SseChannel.USER,
                SESSION_ENDED_EVERYWHERE);
    }

    @Test
    void sessionEnded_WhenReadOnTheCommentChannel_IsRefusedForItsMissingPlanner() {
        SseEnvelope.Wire wire = objectMapper.readValue(SESSION_ENDED_ON_A_DEVICE, SseEnvelope.Wire.class);

        assertThatThrownBy(() -> wire.on(SseChannel.COMMENT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("plannerId");
    }

    @ParameterizedTest
    @ValueSource(strings = {"session:ended", "settings:invalidated"})
    void serverOnlyEnvelope_WhenReadOnTheBroadcastChannel_IsRefusedAsServerOnly(String type) {
        SseEnvelope.Wire wire = objectMapper.readValue(
                "{\"type\":\"" + type + "\",\"userId\":7,\"payload\":{}}", SseEnvelope.Wire.class);

        assertThatThrownBy(() -> wire.on(SseChannel.BROADCAST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(type + " is a server-only type and names no channel but the user one");
    }

    @ParameterizedTest
    @ValueSource(strings = {"session:ended", "settings:invalidated"})
    void serverOnlyEnvelope_WhenReadOnTheCommentChannel_IsRefusedAsServerOnly(String type) {
        SseEnvelope.Wire wire = objectMapper.readValue("{\"type\":\"" + type
                + "\",\"plannerId\":\"11111111-2222-4333-8444-555555555555\",\"entityId\":\"c1\",\"payload\":{}}",
                SseEnvelope.Wire.class);

        assertThatThrownBy(() -> wire.on(SseChannel.COMMENT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(type + " is a server-only type and names no channel but the user one");
    }

    @Test
    void userEnvelope_WhenItsTypeIsUnknown_IsRefusedWhileBeingRead() {
        String unknown = USER_EVENT.replace("notify:comment", "notify:something-this-node-cannot-name");

        assertThatThrownBy(() -> objectMapper.readValue(unknown, SseEnvelope.Wire.class))
                .isInstanceOf(JacksonException.class)
                .hasRootCauseInstanceOf(IllegalArgumentException.class)
                .hasRootCauseMessage("unknown SSE envelope type notify:something-this-node-cannot-name");
    }

    @Test
    void scope_WhenItNamesADevice_CoversOnlyThatDevice() {
        UUID other = UUID.fromString("33333333-4444-4555-8666-777777777777");

        assertThat(new SseEnvelope.Scope.Device(DEVICE).covers(DEVICE)).isTrue();
        assertThat(new SseEnvelope.Scope.Device(DEVICE).covers(other)).isFalse();
        assertThat(new SseEnvelope.Scope.EveryDevice().covers(other)).isTrue();
    }

    @Test
    void commentEnvelope_WhenItExcludesNobody_IsReadForEverySubscriber() {
        String json = COMMENT_EVENT.replace("\"excludeUserId\":42,", "");

        assertRoundTrip(new SseEnvelope.CommentEvent(PLANNER, SseEventType.COMMENT_ADDED, "c1",
                new SseEnvelope.UserExclusion.None(), Map.of("id", "c1")), SseChannel.COMMENT, json);
    }

    @Test
    void commentEnvelope_WhenItCarriesNoPlanner_IsRefused() {
        SseEnvelope.Wire wire = objectMapper.readValue(USER_EVENT, SseEnvelope.Wire.class);

        assertThatThrownBy(() -> wire.on(SseChannel.COMMENT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("plannerId");
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "\"88888888-9999-4aaa-8bbb-cccccccccccc\""})
    void userEvent_WhenThePreviousReleaseCarriesADeviceExclusion_IsReadWithoutIt(String excludeDeviceId) {
        String previousReleaseJson = USER_EVENT.replace("\"payload\"",
                "\"excludeDeviceId\":" + excludeDeviceId + ",\"payload\"");

        assertThat(objectMapper.readValue(previousReleaseJson, SseEnvelope.Wire.class).on(SseChannel.USER))
                .isEqualTo(new SseEnvelope.UserEvent(
                        7L, SseEventType.NOTIFY_COMMENT, "n1", Map.of("id", "n1")));
    }

    @Test
    void userExclusion_WhenNoUserIsExcluded_ExcludesNobody() {
        assertThat(new SseEnvelope.UserExclusion.None().excludes(42L)).isFalse();
        assertThat(new SseEnvelope.UserExclusion.User(42L).excludes(42L)).isTrue();
        assertThat(new SseEnvelope.UserExclusion.User(42L).excludes(7L)).isFalse();
    }

    private void assertRoundTrip(SseEnvelope envelope, SseChannel channel, String previousReleaseJson) {
        assertThat(objectMapper.writeValueAsString(envelope)).isEqualTo(previousReleaseJson);
        assertThat(objectMapper.readValue(previousReleaseJson, SseEnvelope.Wire.class).on(channel))
                .isEqualTo(envelope);
    }
}
