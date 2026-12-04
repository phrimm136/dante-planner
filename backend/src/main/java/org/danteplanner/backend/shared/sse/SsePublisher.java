package org.danteplanner.backend.shared.sse;

import java.util.UUID;

import tools.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.danteplanner.backend.shared.entity.SseEventType;
import org.springframework.stereotype.Service;

@Service
public class SsePublisher {

    private final SseEnvelopeSender sender;

    public SsePublisher(SseChannelSender channelSender, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.sender = new SseEnvelopeSender(channelSender, objectMapper, meterRegistry);
    }

    public void publishUserEvent(Long userId, SseEventType type, String entityId, Object payload) {
        sender.send(SseChannel.USER,
                new SseEnvelope.UserEvent(userId, type, entityId, payload));
    }

    public void publishSettingsInvalidation(Long userId) {
        sender.send(SseChannel.USER, new SseEnvelope.SettingsInvalidation(userId));
    }

    public void publishCommentEvent(UUID plannerId, SseEventType type, String entityId,
            Long authorUserId, Object payload) {
        sender.send(SseChannel.COMMENT, new SseEnvelope.CommentEvent(
                plannerId, type, entityId, new SseEnvelope.UserExclusion.User(authorUserId), payload));
    }

    public void publishBroadcast(Long excludeUserId, SseEventType type, Object payload) {
        sender.send(SseChannel.BROADCAST, new SseEnvelope.Broadcast(
                new SseEnvelope.UserExclusion.User(excludeUserId), type, payload));
    }

    public void publishAccountSuspended(
            Long userId, String reason, SuspensionType suspensionType, int durationMinutes) {
        sender.send(SseChannel.USER, new SseEnvelope.AccountSuspended(userId,
                new AccountSuspendedPayload(suspensionType, reason, durationMinutes)));
    }
}
