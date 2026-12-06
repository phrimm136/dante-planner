package org.danteplanner.backend.shared.ratelimit;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.DefaultClientResources;

import org.danteplanner.backend.shared.redis.RedisRole;
import org.danteplanner.backend.shared.redis.RedisRoleHealth;
import org.danteplanner.backend.shared.redis.RedisRoleProbe;
import org.danteplanner.backend.shared.redis.RoomyProbeTimeouts;
import org.danteplanner.backend.support.Elapsed;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.PongRedis;
import org.danteplanner.backend.support.RedisEndpoints;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitStoreReconnectTest {

    private static final Duration BUCKET_TTL = Duration.ofMinutes(1);
    private static final String NOT_CONNECTED = "Rate-limit store not connected";
    private static final Duration RECOVERY_BOUND = RedisRoleProbe.PROBE_INTERVAL.plus(RedisRoleProbe.PROBE_TIMEOUT);

    private final ClientResources clientResources = DefaultClientResources.create();
    private final RedisRoleHealth health = new RedisRoleHealth();
    private PongRedis redis;

    @BeforeEach
    void setUp() throws IOException {
        redis = new PongRedis();
    }

    @AfterEach
    void tearDown() throws IOException {
        redis.close();
        var _ = clientResources.shutdown();
    }

    @Test
    void probe_WhenTheStoresConnectionDrops_ConnectsAFreshOneWithinTheProbeCadence() throws IOException {
        try (RateLimitStore store = new RateLimitStore(clientResources, redis.host(), redis.port(), BUCKET_TTL);
                RedisRoleProbe probe = new RedisRoleProbe(clientResources,
                        RedisEndpoints.everyRoleAt(redis.host(), redis.port()), health, List.of(store),
                        RoomyProbeTimeouts.STARTUP_ONLY)) {
            probe.probeAtStartup();
            Hang.until(() -> {
                probe.probe();
                return health.isAvailable(RedisRole.RATE_LIMIT) && serves(store);
            }, "the probe connecting the rate-limit store before the drop");

            redis.dropClients();
            Hang.until(() -> !serves(store), "the rate-limit store noticing its dropped connection");
            Elapsed recovery = Elapsed.start();

            Hang.until(() -> {
                probe.probe();
                return serves(store) && health.isAvailable(RedisRole.RATE_LIMIT);
            }, "the probe connecting the rate-limit store again");

            recovery.isWithin(RECOVERY_BOUND);
        }
    }

    @Test
    void connect_WhenTheConnectionIsOpen_AnswersAtOnceWithoutAnotherAttempt() throws IOException {
        try (RateLimitStore store = new RateLimitStore(clientResources, redis.host(), redis.port(), BUCKET_TTL)) {
            Hang.until(() -> store.connect().isDone() && serves(store), "the first connect");

            assertThat(store.connect()).isCompletedWithValue(null);
            assertThat(redis.acceptedConnections()).isEqualTo(1);
        }
    }

    @Test
    void builder_WhenTheConnectionDroppedAndNoConnectFollowed_FailsAsNotConnected() throws IOException {
        try (RateLimitStore store = new RateLimitStore(clientResources, redis.host(), redis.port(), BUCKET_TTL)) {
            Hang.until(() -> store.connect().isDone() && serves(store), "the first connect");

            redis.dropClients();

            Hang.until(() -> !serves(store), "the rate-limit store noticing its dropped connection");
            assertThat(redis.acceptedConnections()).isEqualTo(1);
        }
    }

    @Test
    void connect_WhenTheStoreIsClosed_FailsAtOnceWithoutConnecting() {
        RateLimitStore store = new RateLimitStore(clientResources, redis.host(), redis.port(), BUCKET_TTL);

        store.close();

        assertThat(store.connect()).isCompletedExceptionally();
        assertThat(redis.acceptedConnections()).isZero();
    }

    private static boolean serves(RateLimitStore store) {
        try {
            var _ = store.builder();
            return true;
        } catch (RedisConnectionException notConnected) {
            assertThat(notConnected).hasMessage(NOT_CONNECTED);
            return false;
        }
    }
}
