package org.danteplanner.backend.shared.sse;

import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.shared.security.Viewer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.util.UUID;
import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.danteplanner.backend.shared.entity.SseEventType;

@Service
@Slf4j
public class SseService extends AbstractSseService<Long> {

    private static final long HEARTBEAT_INTERVAL_MS = SseConstants.USER_STREAM_HEARTBEAT_INTERVAL_MS;

    private static final Duration SETTINGS_CACHE_TTL = Duration.ofMinutes(5);
    private static final long SETTINGS_CACHE_MAX_ENTRIES = 10_000;

    private final ObjectMapper objectMapper;
    private final NotificationPreferenceProvider preferenceProvider;
    private final StreamAccountProvider accountProvider;
    private final StreamSessionProvider sessionProvider;

    public SseService(
            ObjectMapper objectMapper,
            NotificationPreferenceProvider preferenceProvider,
            StreamAccountProvider accountProvider,
            StreamSessionProvider sessionProvider,
            @Qualifier(SseHeartbeatWorkerConfig.SSE_HEARTBEAT_WORKER) TaskExecutor heartbeatWorker,
            StreamSpread spread,
            Clock clock) {
        super(StreamKind.USER, heartbeatWorker, spread, clock);
        this.objectMapper = objectMapper;
        this.preferenceProvider = preferenceProvider;
        this.accountProvider = accountProvider;
        this.sessionProvider = sessionProvider;
    }

    private record ConnectedPayload(String account) {
    }

    private final Cache<Long, NotificationPreferenceProvider.Preferences> settingsCache = Caffeine.newBuilder()
            .expireAfterWrite(SETTINGS_CACHE_TTL)
            .maximumSize(SETTINGS_CACHE_MAX_ENTRIES)
            .build();

    public SseEmitter subscribe(Long userId, UUID deviceId, StreamSessionProvider.PresentedTokens presented)
            throws IOException {
        SseEmitter emitter = register(userId, deviceId, new Viewer.Member(userId));
        switch (sessionProvider.sessionOf(presented)) {
            case LIVE -> { }
            case REVOKED -> endMatching(userId, entry -> entry.emitter().equals(emitter), StreamEnd.SESSION_ENDED);
        }
        return emitter;
    }

    public void sendToUser(Long userId, SseEventType eventType, Object data) {
        if (!isTypeAllowed(userId, eventType)) {
            log.debug("Event {} blocked by settings for user {}", eventType.getValue(), userId);
            return;
        }

        var userEmitters = emitters.get(userId);
        if (userEmitters == null || userEmitters.isEmpty()) {
            return;
        }

        String jsonData;
        try {
            jsonData = objectMapper.writeValueAsString(data);
        } catch (JacksonException e) {
            log.error("Failed to serialize event data for type {}", eventType.getValue(), e);
            return;
        }

        for (EmitterEntry entry : userEmitters) {
            switch (deliver(userId, entry, SseEmitter.event().name(eventType.getValue()).data(jsonData),
                    StreamEnd.SEND_FAILED)) {
                case SENT -> log.debug("Sent {} to user {} device {}", eventType.getValue(), userId, entry.deviceId());
                case FAILED -> { }
            }
        }
    }

    public void broadcastToAll(SseEnvelope.UserExclusion exclusion, SseEventType eventType, Object data) {
        String jsonData;
        try {
            jsonData = objectMapper.writeValueAsString(data);
        } catch (JacksonException e) {
            log.error("Failed to serialize broadcast data for type {}", eventType.getValue(), e);
            return;
        }

        int sentCount = 0;
        for (var entry : emitters.entrySet()) {
            Long userId = entry.getKey();

            if (exclusion.excludes(userId)) {
                continue;
            }

            if (!isTypeAllowed(userId, eventType)) {
                continue;
            }

            for (EmitterEntry emitterEntry : entry.getValue()) {
                switch (deliver(userId, emitterEntry, SseEmitter.event().name(eventType.getValue()).data(jsonData),
                        StreamEnd.SEND_FAILED)) {
                    case SENT -> sentCount++;
                    case FAILED -> { }
                }
            }
        }

        log.info("Broadcast {} to {} devices (excluding user {}, total connected users: {})",
                eventType.getValue(), sentCount, exclusion.describe(), emitters.size());
    }

    public void notifyAccountSuspended(Long userId, Object payload) {
        sendToUser(userId, SseEventType.ACCOUNT_SUSPENDED, payload);
        log.info("Sent account_suspended notification to user {}", userId);
    }

    public void invalidateSettingsCache(Long userId) {
        settingsCache.invalidate(userId);
        log.debug("Invalidated settings cache for user {}", userId);
    }

    public void endSessionStreams(Long userId, SseEnvelope.Scope scope) {
        endMatching(userId, entry -> scope.covers(entry.deviceId()), StreamEnd.SESSION_ENDED);
    }

    public int getActiveConnectionCount(Long userId) {
        return connectionCount(userId);
    }

    @Scheduled(fixedRate = HEARTBEAT_INTERVAL_MS)
    public void sweepSseHeartbeats() {
        sweepHeartbeatConnections();
    }

    @Scheduled(fixedRate = CLEANUP_INTERVAL_MS)
    public void cleanupZombieConnections() {
        int removed = cleanupConnections();
        if (removed > 0) {
            log.debug("Cleanup removed {} zombie SSE connections", removed);
        }
    }

    @Override
    protected String connectedPayload(Long userId) {
        String account = accountProvider.accountOf(userId);
        return objectMapper.writeValueAsString(new ConnectedPayload(account));
    }

    @Override
    protected void beforeRegister(Long userId, CopyOnWriteArrayList<EmitterEntry> connections) {
        if (connections.size() >= SseConstants.MAX_CONNECTIONS_PER_ACCOUNT) {
            throw SseCapacityExceededException.account(userId, SseConstants.MAX_CONNECTIONS_PER_ACCOUNT);
        }
    }

    @Override
    protected void afterRegister(Long userId) {
        cacheSettingsIfAbsent(userId);
    }

    @Override
    protected void afterKeyRemoved(Long userId) {
        settingsCache.invalidate(userId);
    }

    private boolean isTypeAllowed(Long userId, SseEventType type) {
        NotificationPreferenceProvider.Preferences settings = cacheSettingsIfAbsent(userId);

        return switch (type) {
            case NOTIFY_COMMENT -> settings.notifyComments() == NotificationSetting.ON;
            case NOTIFY_RECOMMENDED -> settings.notifyRecommendations() == NotificationSetting.ON;
            case NOTIFY_PUBLISHED -> settings.notifyNewPublications() == NotificationSetting.ON;
            case COMMENT_ADDED, ACCOUNT_SUSPENDED -> true;
        };
    }

    private NotificationPreferenceProvider.Preferences cacheSettingsIfAbsent(Long userId) {
        return settingsCache.get(userId, preferenceProvider::preferencesOf);
    }
}
