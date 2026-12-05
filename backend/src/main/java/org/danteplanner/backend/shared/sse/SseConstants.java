package org.danteplanner.backend.shared.sse;

import java.time.Duration;

import org.danteplanner.backend.shared.config.TimeoutHierarchy;

public final class SseConstants {

    public static final Duration STREAM_LIFETIME_MIN = Duration.ofMinutes(45);

    public static final Duration STREAM_LIFETIME_MAX = Duration.ofMinutes(75);

    public static final Duration DRAIN_RETRY_MAX = Duration.ofSeconds(30);

    public static final Duration FAN_OUT_HANDLER_TERMINATION = Duration.ofMillis(
            TimeoutHierarchy.POOL_ACQUIRE_TIMEOUT_MS + TimeoutHierarchy.JDBC_SOCKET_TIMEOUT_MS);

    public static final int MAX_CONNECTIONS_PER_ACCOUNT = 10;

    public static final int HEARTBEAT_WORKER_POOL_SIZE = 8;

    public static final long USER_STREAM_HEARTBEAT_INTERVAL_MS = 10_000L;

    public static final long COMMENT_STREAM_HEARTBEAT_INTERVAL_MS = 15_000L;

    public static final int CAPACITY_RETRY_AFTER_SECONDS = 13;

    public static final int PUBLISH_MAX_ATTEMPTS = 3;

    public static final long PUBLISH_RETRY_DELAY_MS = 50L;

    public static final double PUBLISH_RETRY_MULTIPLIER = 2.0;

    private SseConstants() {
    }
}
