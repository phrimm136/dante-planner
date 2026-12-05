package org.danteplanner.backend.support;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import tools.jackson.databind.ObjectMapper;

import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.shared.sse.SseChannel;
import org.danteplanner.backend.shared.sse.ServerEventType;
import org.danteplanner.backend.shared.sse.SseEnvelope;

public final class SseTopicRecorder implements AutoCloseable {

    private final Envelopes envelopes = new Envelopes();
    private final Map<String, CountDownLatch> fences = new ConcurrentHashMap<>();
    private final String fenceTopic = "sse:recorder-fence:" + UUID.randomUUID();
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate fencePublisher;
    private final RedisMessageListenerContainer container;

    private SseTopicRecorder(RedisConnectionFactory connectionFactory, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.fencePublisher = new StringRedisTemplate(connectionFactory);
        this.container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.setTaskExecutor(new SyncTaskExecutor());
        container.addMessageListener(this::onMessage, List.of(
                new ChannelTopic(SseChannel.USER.topic()),
                new ChannelTopic(SseChannel.COMMENT.topic()),
                new ChannelTopic(SseChannel.BROADCAST.topic()),
                new ChannelTopic(fenceTopic)));
        container.afterPropertiesSet();
        try {
            container.start();
        } catch (RuntimeException notStarted) {
            try {
                container.destroy();
            } catch (Exception destroyFailure) {
                notStarted.addSuppressed(destroyFailure);
            }
            throw notStarted;
        }
    }

    public static SseTopicRecorder open(RedisConnectionFactory connectionFactory, ObjectMapper objectMapper) {
        SseTopicRecorder recorder = new SseTopicRecorder(connectionFactory, objectMapper);
        try {
            recorder.fence();
        } catch (RuntimeException | AssertionError notReady) {
            try {
                recorder.close();
            } catch (RuntimeException closeFailure) {
                notReady.addSuppressed(closeFailure);
            }
            throw notReady;
        }
        return recorder;
    }

    public List<SseEnvelope.Wire> userEvents(Long userId) {
        return envelopes.userEvents(userId);
    }

    public List<SseEnvelope.Wire> userEvents(Long userId, SseEventType type) {
        return envelopes.userEvents(userId, new SseEnvelope.WireType.Client(type));
    }

    public List<SseEnvelope.Wire> userEvents(Long userId, ServerEventType type) {
        return envelopes.userEvents(userId, new SseEnvelope.WireType.Server(type));
    }

    public List<SseEnvelope.Wire> commentEvents(UUID plannerId) {
        return envelopes.commentEvents(plannerId);
    }

    public List<SseEnvelope.Wire> commentEvents(UUID plannerId, SseEventType type) {
        return envelopes.commentEvents(plannerId, new SseEnvelope.WireType.Client(type));
    }

    public List<SseEnvelope.Wire> broadcasts(Predicate<SseEnvelope.Wire> envelope) {
        return envelopes.broadcasts(envelope);
    }

    public List<SseEnvelope.Wire> broadcasts(SseEventType type, Predicate<Object> payload) {
        return envelopes.broadcasts(new SseEnvelope.WireType.Client(type), payload);
    }

    public List<SseEnvelope.Wire> awaitUserEvents(Long userId, SseEventType type, Duration timeout) {
        return awaitUserEvents(userId, new SseEnvelope.WireType.Client(type), timeout);
    }

    public List<SseEnvelope.Wire> awaitUserEvents(Long userId, ServerEventType type, Duration timeout) {
        return awaitUserEvents(userId, new SseEnvelope.WireType.Server(type), timeout);
    }

    private List<SseEnvelope.Wire> awaitUserEvents(Long userId, SseEnvelope.WireType type, Duration timeout) {
        return envelopes.await(() -> envelopes.userEvents(userId, type), timeout,
                "a " + type + " envelope for user " + userId);
    }

    public List<SseEnvelope.Wire> awaitCommentEvents(UUID plannerId, SseEventType type, Duration timeout) {
        return envelopes.await(() -> envelopes.commentEvents(plannerId, new SseEnvelope.WireType.Client(type)), timeout,
                "a " + type + " envelope for planner " + plannerId);
    }

    public List<SseEnvelope.Wire> awaitBroadcasts(SseEventType type, Predicate<Object> payload, Duration timeout) {
        return envelopes.await(() -> envelopes.broadcasts(new SseEnvelope.WireType.Client(type), payload), timeout,
                "a matching " + type + " broadcast");
    }

    public void fence() {
        String marker = UUID.randomUUID().toString();
        CountDownLatch arrived = new CountDownLatch(1);
        fences.put(marker, arrived);
        try {
            fencePublisher.convertAndSend(fenceTopic, marker);
            Hang.await(arrived, "the recorder's fence marker coming back");
        } finally {
            fences.remove(marker);
        }
    }

    @Override
    public void close() {
        try {
            container.stop();
            container.destroy();
        } catch (Exception e) {
            throw new IllegalStateException("could not close the SSE topic recorder", e);
        }
    }

    private void onMessage(Message message, byte[] pattern) {
        String topic = new String(message.getChannel(), StandardCharsets.UTF_8);
        if (topic.equals(fenceTopic)) {
            CountDownLatch arrived = fences.get(new String(message.getBody(), StandardCharsets.UTF_8));
            if (arrived != null) {
                arrived.countDown();
            }
            return;
        }
        SseChannel channel = SseChannel.fromTopic(topic);
        envelopes.record(channel, objectMapper.readValue(message.getBody(), SseEnvelope.Wire.class));
    }

    static final class Envelopes {

        private record Recorded(SseChannel channel, SseEnvelope.Wire envelope) {
        }

        private final List<Recorded> recorded = new ArrayList<>();

        synchronized void record(SseChannel channel, SseEnvelope.Wire envelope) {
            recorded.add(new Recorded(channel, envelope));
        }

        List<SseEnvelope.Wire> userEvents(Long userId) {
            return matching(SseChannel.USER, envelope -> Objects.equals(envelope.userId(), userId));
        }

        List<SseEnvelope.Wire> userEvents(Long userId, SseEnvelope.WireType type) {
            return matching(SseChannel.USER, envelope -> envelope.type().equals(type)
                    && Objects.equals(envelope.userId(), userId));
        }

        List<SseEnvelope.Wire> commentEvents(UUID plannerId) {
            return matching(SseChannel.COMMENT, envelope -> plannerId.toString().equals(envelope.plannerId()));
        }

        List<SseEnvelope.Wire> commentEvents(UUID plannerId, SseEnvelope.WireType type) {
            return matching(SseChannel.COMMENT, envelope -> envelope.type().equals(type)
                    && plannerId.toString().equals(envelope.plannerId()));
        }

        List<SseEnvelope.Wire> broadcasts(Predicate<SseEnvelope.Wire> envelope) {
            return matching(SseChannel.BROADCAST, envelope);
        }

        List<SseEnvelope.Wire> broadcasts(SseEnvelope.WireType type, Predicate<Object> payload) {
            return matching(SseChannel.BROADCAST, envelope -> envelope.type().equals(type)
                    && payload.test(envelope.payload()));
        }

        List<SseEnvelope.Wire> await(Supplier<List<SseEnvelope.Wire>> query, Duration timeout, String what) {
            new Hang.Bound(timeout).until(() -> !query.get().isEmpty(), what);
            return query.get();
        }

        private synchronized List<SseEnvelope.Wire> matching(SseChannel channel, Predicate<SseEnvelope.Wire> filter) {
            return recorded.stream()
                    .filter(entry -> entry.channel() == channel)
                    .map(Recorded::envelope)
                    .filter(filter)
                    .toList();
        }
    }
}
