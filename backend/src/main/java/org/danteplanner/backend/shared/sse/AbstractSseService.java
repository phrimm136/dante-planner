package org.danteplanner.backend.shared.sse;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.shared.MutableState;
import org.danteplanner.backend.shared.failure.CommandOutcome;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.security.Viewer;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.task.TaskExecutor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Predicate;

@Slf4j
public abstract class AbstractSseService<K> implements ApplicationListener<ContextClosedEvent>, MeterBinder {

    protected static final long CLEANUP_INTERVAL_MS = 60_000L;

    static final String CONNECTIONS_GAUGE = "sse.connections";

    static final String STREAM_TAG = "stream";

    @MutableState
    protected final ConcurrentHashMap<K, CopyOnWriteArrayList<EmitterEntry>> emitters = new ConcurrentHashMap<>();

    private final StreamKind kind;

    private final TaskExecutor heartbeatWorker;

    private final StreamSpread spread;

    private final Clock clock;

    @MutableState
    private volatile Phase phase = Phase.SERVING;

    protected AbstractSseService(StreamKind kind, TaskExecutor heartbeatWorker, StreamSpread spread, Clock clock) {
        this.kind = kind;
        this.heartbeatWorker = heartbeatWorker;
        this.spread = spread;
        this.clock = clock;
    }

    /**
     * {@code deviceId} is client-supplied; the subscriber comes from the authenticated principal, so
     * only it is safe to address or exclude by.
     */
    protected record EmitterEntry(UUID deviceId, Viewer subscriber, SseEmitter emitter, Instant opened) {}

    protected enum StreamKind {
        USER("user"),
        COMMENT("comment");

        private final String label;

        StreamKind(String label) {
            this.label = label;
        }
    }

    protected enum StreamEnd {
        COMPLETED,
        TIMED_OUT,
        ERRORED,
        REGISTRATION_FAILED,
        HEARTBEAT_FAILED,
        PROBE_FAILED,
        SEND_FAILED,
        DRAINED,
        SESSION_ENDED
    }

    protected enum DeliveryOutcome implements CommandOutcome {
        SENT,
        FAILED
    }

    private enum Phase {
        SERVING,
        CLOSING
    }

    private enum Departure {
        ABSENT,
        LEAVES_OTHERS,
        LEAVES_NONE
    }

    protected SseEmitter register(K key, UUID deviceId, Viewer subscriber) throws IOException {
        SseEmitter emitter = new SseEmitter(spread.lifetime().toMillis());
        switch (phase) {
            case CLOSING -> endWithDrainRetry(emitter);
            case SERVING -> open(key, deviceId, subscriber, emitter);
        }
        return emitter;
    }

    private void open(K key, UUID deviceId, Viewer subscriber, SseEmitter emitter) throws IOException {
        String payload = connectedPayload(key);
        emitter.send(SseEmitter.event().reconnectTime(0).name("connected").data(payload));
        EmitterEntry entry = new EmitterEntry(deviceId, subscriber, emitter, clock.instant());
        emitters.compute(key, (k, existing) -> {
            var connections = existing != null ? existing : new CopyOnWriteArrayList<EmitterEntry>();
            beforeRegister(key, connections);
            connections.add(entry);
            return connections;
        });
        log.info("SSE subscribed: stream={} key={} device={}", kind.label, key, deviceId);
        try {
            afterRegister(key);
        } catch (RuntimeException failure) {
            remove(key, entry, StreamEnd.REGISTRATION_FAILED);
            throw failure;
        }

        emitter.onCompletion(() -> remove(key, entry, StreamEnd.COMPLETED));
        emitter.onTimeout(() -> remove(key, entry, StreamEnd.TIMED_OUT));
        emitter.onError(e -> remove(key, entry, StreamEnd.ERRORED));

        switch (phase) {
            case CLOSING -> drain(key, entry);
            case SERVING -> { }
        }
    }

    protected void remove(K key, EmitterEntry entry, StreamEnd cause) {
        detach(key, entry, cause, () -> { });
    }

    private void detach(K key, EmitterEntry entry, StreamEnd cause, Runnable onDeparted) {
        Departure[] departure = {Departure.ABSENT};
        emitters.computeIfPresent(key, (k, connections) -> {
            departure[0] = departureOf(connections, entry);
            connections.remove(entry);
            return switch (departure[0]) {
                case ABSENT, LEAVES_OTHERS -> connections;
                case LEAVES_NONE -> null;
            };
        });
        switch (departure[0]) {
            case ABSENT -> { }
            case LEAVES_OTHERS -> {
                logEnded(key, entry, cause);
                onDeparted.run();
            }
            case LEAVES_NONE -> {
                afterKeyRemoved(key);
                logEnded(key, entry, cause);
                onDeparted.run();
            }
        }
    }

    protected void endMatching(K key, Predicate<EmitterEntry> ends, StreamEnd cause) {
        Option.fromNullable(emitters.get(key)).stream()
                .flatMap(List::stream)
                .filter(ends)
                .forEach(entry -> detach(key, entry, cause, () -> complete(entry.emitter())));
    }

    private static void complete(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (IllegalStateException e) {
            log.debug("Completing an ended SSE emitter failed", e);
        }
    }

    private static Departure departureOf(List<EmitterEntry> connections, EmitterEntry entry) {
        if (!connections.contains(entry)) {
            return Departure.ABSENT;
        }
        return connections.size() == 1 ? Departure.LEAVES_NONE : Departure.LEAVES_OTHERS;
    }

    private void logEnded(K key, EmitterEntry entry, StreamEnd cause) {
        log.info("SSE ended: stream={} key={} device={} cause={} age={}s", kind.label, key, entry.deviceId(), cause,
                Duration.between(entry.opened(), clock.instant()).toSeconds());
    }

    protected int connectionCount(K key) {
        var connections = emitters.get(key);
        return connections != null ? connections.size() : 0;
    }

    protected int totalConnectionCount() {
        int total = 0;
        for (var connections : emitters.values()) {
            total += connections.size();
        }
        return total;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder(CONNECTIONS_GAUGE, this, service -> service.totalConnectionCount())
                .tag(STREAM_TAG, kind.label)
                .strongReference(true)
                .register(registry);
    }

    protected DeliveryOutcome deliver(
            K key, EmitterEntry entry, SseEmitter.SseEventBuilder event, StreamEnd onFailure) {
        try {
            entry.emitter().send(event);
            return DeliveryOutcome.SENT;
        } catch (IOException | IllegalStateException e) {
            log.debug("SSE send to device {} failed ({})", entry.deviceId(), onFailure, e);
            remove(key, entry, onFailure);
            return DeliveryOutcome.FAILED;
        }
    }

    /**
     * An SSE send blocks for as long as the peer's receive window stays full.
     */
    protected void sweepHeartbeatConnections() {
        emitters.forEach((key, connections) -> {
            for (EmitterEntry entry : connections) {
                heartbeatWorker.execute(() ->
                        deliver(key, entry, SseEmitter.event().comment("heartbeat"), StreamEnd.HEARTBEAT_FAILED));
            }
        });
    }

    protected int cleanupConnections() {
        int removed = 0;
        for (var entry : emitters.entrySet()) {
            K key = entry.getKey();
            for (EmitterEntry connection : entry.getValue()) {
                switch (deliver(key, connection, SseEmitter.event().comment("probe"), StreamEnd.PROBE_FAILED)) {
                    case SENT -> { }
                    case FAILED -> removed++;
                }
            }
        }
        return removed;
    }

    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        phase = Phase.CLOSING;
        List<CompletableFuture<Void>> ends = new ArrayList<>();
        emitters.forEach((key, connections) -> connections.forEach(entry ->
                detach(key, entry, StreamEnd.DRAINED, () -> ends.add(endOnWorker(entry.emitter())))));
        CompletableFuture.allOf(ends.toArray(CompletableFuture[]::new)).join();
    }

    private CompletableFuture<Void> endOnWorker(SseEmitter emitter) {
        Duration retry = spread.drainRetry();
        try {
            return CompletableFuture.runAsync(() -> endWithRetry(emitter, retry), heartbeatWorker);
        } catch (RejectedExecutionException rejected) {
            log.debug("The SSE worker refused a drain task; ending the stream on the closing thread", rejected);
            endWithRetry(emitter, retry);
            return CompletableFuture.completedFuture(null);
        }
    }

    private void drain(K key, EmitterEntry entry) {
        detach(key, entry, StreamEnd.DRAINED, () -> endWithDrainRetry(entry.emitter()));
    }

    private void endWithDrainRetry(SseEmitter emitter) {
        endWithRetry(emitter, spread.drainRetry());
    }

    private static void endWithRetry(SseEmitter emitter, Duration retry) {
        try {
            emitter.send(SseEmitter.event().reconnectTime(retry.toMillis()));
        } catch (IOException | IllegalStateException e) {
            log.debug("Sending the drain retry to an SSE emitter failed", e);
        }
        try {
            emitter.complete();
        } catch (IllegalStateException e) {
            log.debug("Completing an SSE emitter on shutdown failed", e);
        }
    }

    protected String connectedPayload(K key) {
        return "{}";
    }

    protected void beforeRegister(K key, CopyOnWriteArrayList<EmitterEntry> connections) {
    }

    protected void afterRegister(K key) {
    }

    protected void afterKeyRemoved(K key) {
    }
}
