package org.danteplanner.backend.shared.sse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.data.redis.connection.DefaultMessage;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.ObjectMapper;
import org.danteplanner.backend.support.FakeStreamSessions;
import org.danteplanner.backend.support.TestJsonMappers;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.entity.SseEventType;
import static org.danteplanner.backend.shared.dto.NotificationSetting.ON;

class SseRedisSubscriberTest {

    private final ObjectMapper objectMapper = TestJsonMappers.springDefaults().rebuild()
            .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();
    private final RecordingSseService sseService = new RecordingSseService(objectMapper);
    private final List<SseEnvelope.CommentEvent> commentDeliveries = new ArrayList<>();
    private final SseRedisSubscriber subscriber = new SseRedisSubscriber(
            sseService, (envelope, clientPayload) -> commentDeliveries.add(envelope), objectMapper);

    @Test
    void sessionEnded_WhenDelivered_EndsTheScopedStreamsAndSendsNothing() throws Exception {
        SseEnvelope.Scope scope = new SseEnvelope.Scope.Device(UUID.fromString("22222222-3333-4444-8555-666666666666"));
        byte[] body = objectMapper.writeValueAsBytes(new SseEnvelope.SessionEnded(7L, scope));

        subscriber.onMessage(
                new DefaultMessage(SseChannel.USER.topic().getBytes(StandardCharsets.UTF_8), body), null);

        assertThat(sseService.sessionEnds).containsExactly(new SessionEnd(7L, scope));
        assertThat(sseService.userSends).isEmpty();
        assertThat(sseService.broadcasts).isEmpty();
        assertThat(commentDeliveries).isEmpty();
    }

    @Test
    void envelope_WhenItsTypeIsUnknown_IsDroppedWithoutThrowingAndSendsNothing() {
        byte[] body = "{\"type\":\"notify:something-this-node-cannot-name\",\"userId\":7,\"entityId\":\"n1\",\"payload\":{}}"
                .getBytes(StandardCharsets.UTF_8);

        assertThatCode(() -> subscriber.onMessage(
                new DefaultMessage(SseChannel.USER.topic().getBytes(StandardCharsets.UTF_8), body), null))
                .doesNotThrowAnyException();

        assertThat(sseService.userSends).isEmpty();
        assertThat(sseService.sessionEnds).isEmpty();
    }

    @Test
    void broadcast_WhenDelivered_PassesTheExcludedUserOn() throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(
                new SseEnvelope.Broadcast(new SseEnvelope.UserExclusion.User(7L), SseEventType.NOTIFY_PUBLISHED, Map.of("plannerId", "p-1")));

        subscriber.onMessage(
                new DefaultMessage(SseChannel.BROADCAST.topic().getBytes(StandardCharsets.UTF_8), body), null);

        assertThat(sseService.broadcasts).singleElement()
                .isEqualTo(new Broadcast(new SseEnvelope.UserExclusion.User(7L), SseEventType.NOTIFY_PUBLISHED));
    }

    @Test
    void userEvent_WhenDelivered_SendsToTheUser() throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(new SseEnvelope.UserEvent(7L, SseEventType.NOTIFY_COMMENT, "n1",
                Map.of("id", "n1")));

        subscriber.onMessage(
                new DefaultMessage(SseChannel.USER.topic().getBytes(StandardCharsets.UTF_8), body), null);

        assertThat(sseService.userSends).singleElement().isEqualTo(new UserSend(7L, SseEventType.NOTIFY_COMMENT));
    }

    @Test
    void broadcast_WhenNoUserIsExcluded_ReachesEverySubscriber() throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(new SseEnvelope.Broadcast(new SseEnvelope.UserExclusion.None(),
                SseEventType.NOTIFY_PUBLISHED, Map.of("plannerId", "p-1")));

        subscriber.onMessage(
                new DefaultMessage(SseChannel.BROADCAST.topic().getBytes(StandardCharsets.UTF_8), body), null);

        assertThat(sseService.broadcasts).singleElement()
                .isEqualTo(new Broadcast(new SseEnvelope.UserExclusion.None(), SseEventType.NOTIFY_PUBLISHED));
    }

    private record UserSend(Long userId, SseEventType eventType) {
    }

    private record Broadcast(SseEnvelope.UserExclusion exclusion, SseEventType eventType) {
    }

    private record SessionEnd(Long userId, SseEnvelope.Scope scope) {
    }

    private static final class RecordingSseService extends SseService {

        private final List<Broadcast> broadcasts = new ArrayList<>();
        private final List<UserSend> userSends = new ArrayList<>();
        private final List<SessionEnd> sessionEnds = new ArrayList<>();

        RecordingSseService(ObjectMapper objectMapper) {
            super(objectMapper, userId -> new NotificationPreferenceProvider.Preferences(ON, ON, ON),
                    userId -> "ab12c", new FakeStreamSessions(), new SyncTaskExecutor(), new UniformStreamSpread(), SseShutdownDrainTest.FIXED_CLOCK);
        }

        @Override
        public void broadcastToAll(SseEnvelope.UserExclusion exclusion, SseEventType eventType, Object data) {
            broadcasts.add(new Broadcast(exclusion, eventType));
        }

        @Override
        public void sendToUser(Long userId, SseEventType eventType, Object data) {
            userSends.add(new UserSend(userId, eventType));
        }

        @Override
        public void endSessionStreams(Long userId, SseEnvelope.Scope scope) {
            sessionEnds.add(new SessionEnd(userId, scope));
        }
    }
}
