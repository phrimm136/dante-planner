package org.danteplanner.backend.shared.config;

import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.types.RedisClientInfo;

import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.DefaultClientResources;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.testcontainers.containers.GenericContainer;

import org.danteplanner.backend.shared.config.RedisConnectionConfig.Endpoints;
import org.danteplanner.backend.shared.config.RedisConnectionConfig.Endpoints.Endpoint;
import org.danteplanner.backend.shared.redis.RedisRole;
import org.danteplanner.backend.shared.redis.RedisRoleHealth;
import org.danteplanner.backend.shared.redis.RedisRoleProbe;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.OwnThread;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Opens Redis connections while every worker of the ForkJoin common pool is parked: an
 * authenticated connect must finish on threads the application owns.
 */
@Tag("containerized")
@Isolated
class RedisHandshakeCommonPoolIT {

    private static final String REDIS_IMAGE = "redis:7-alpine";
    private static final String PASSWORD = "handshake-secret";
    private static final int REDIS_PORT = 6379;
    private static final String PONG = "PONG";
    private static final String PING_COMMAND = "ping";
    private static final String CONNECTIONS_RECEIVED = "total_connections_received";

    @SuppressWarnings("resource")
    private static final GenericContainer<?> SECURED_REDIS = new GenericContainer<>(REDIS_IMAGE)
            .withExposedPorts(REDIS_PORT)
            .withCommand("redis-server", "--requirepass", PASSWORD);

    @SuppressWarnings("resource")
    private static final GenericContainer<?> OPEN_REDIS = new GenericContainer<>(REDIS_IMAGE)
            .withExposedPorts(REDIS_PORT);

    @BeforeAll
    static void startRedis() {
        SECURED_REDIS.start();
        OPEN_REDIS.start();
    }

    @AfterAll
    static void stopRedis() {
        OPEN_REDIS.stop();
        SECURED_REDIS.stop();
    }

    @Test
    void connectionFactory_WhenCommonPoolIsBlocked_AuthenticatesAndAnswersPing() {
        LettuceConnectionFactory factory = started(securedConfiguration());
        try (BlockedCommonPool _ = BlockedCommonPool.everyWorker()) {
            assertThat(ping(template(factory))).isEqualTo(PONG);
        } finally {
            factory.destroy();
        }
    }

    @Test
    void connectionFactory_WhenPasswordlessAndCommonPoolIsBlocked_AnswersPing() {
        LettuceConnectionFactory factory = started(
                new RedisStandaloneConfiguration(OPEN_REDIS.getHost(), OPEN_REDIS.getMappedPort(REDIS_PORT)));
        try (BlockedCommonPool _ = BlockedCommonPool.everyWorker()) {
            assertThat(ping(template(factory))).isEqualTo(PONG);
        } finally {
            factory.destroy();
        }
    }

    @Test
    void connectionFactory_WhenServerDropsTheConnectionWhileCommonPoolIsBlocked_ReconnectsAndAnswersPing() {
        LettuceConnectionFactory factory = started(securedConfiguration());
        LettuceConnectionFactory killer = started(securedConfiguration());
        try {
            StringRedisTemplate dropped = template(factory);
            StringRedisTemplate killing = template(killer);
            assertThat(ping(dropped)).isEqualTo(PONG);
            assertThat(ping(killing)).isEqualTo(PONG);
            long connectionsBefore = connectionsReceived(killing);
            try (BlockedCommonPool _ = BlockedCommonPool.everyWorker()) {
                RedisClientInfo pinged = clients(killing).stream()
                        .filter(client -> PING_COMMAND.equals(client.getLastCommand()))
                        .findFirst().orElseThrow();
                String address = pinged.getAddressPort();
                int portStart = address.lastIndexOf(':');
                killing.execute((RedisCallback<Void>) connection -> {
                    connection.serverCommands().killClient(
                            address.substring(0, portStart), Integer.parseInt(address.substring(portStart + 1)));
                    return null;
                });
                Hang.until(() -> connectedClients(killing) == 1, "the server closing the dropped connection");

                assertThat(ping(dropped)).isEqualTo(PONG);
                assertThat(connectionsReceived(killing)).isEqualTo(connectionsBefore + 1);
            }
        } finally {
            killer.destroy();
            factory.destroy();
        }
    }

    @Test
    void roleProbe_WhenCommonPoolIsBlocked_ConnectsEveryRoleWithThePassword() {
        Endpoint secured = new Endpoint(SECURED_REDIS.getHost(), SECURED_REDIS.getMappedPort(REDIS_PORT),
                Integer.parseInt(Endpoint.DEFAULT_BUCKET_TTL_SECONDS), PASSWORD);
        RedisConnectionConfig connections =
                new RedisConnectionConfig(new Endpoints(secured, secured, secured, secured));
        ClientResources clientResources = DefaultClientResources.create();
        RedisRoleHealth health = new RedisRoleHealth();
        try (BlockedCommonPool _ = BlockedCommonPool.everyWorker();
                RedisRoleProbe probe = new RedisRoleProbe(clientResources, connections, health, List.of(),
                        RedisRoleProbe.Timeouts.PRODUCTION)) {
            probe.probeAtStartup();

            assertThat(Arrays.stream(RedisRole.values()).filter(role -> !health.isAvailable(role)).toList())
                    .isEmpty();
        } finally {
            var _ = clientResources.shutdown();
        }
    }

    private static RedisStandaloneConfiguration securedConfiguration() {
        RedisStandaloneConfiguration configuration =
                new RedisStandaloneConfiguration(SECURED_REDIS.getHost(), SECURED_REDIS.getMappedPort(REDIS_PORT));
        configuration.setPassword(RedisPassword.of(PASSWORD));
        return configuration;
    }

    private static LettuceConnectionFactory started(RedisStandaloneConfiguration configuration) {
        LettuceConnectionFactory factory = BoundedRedisConnections.connectionFactory(configuration);
        factory.afterPropertiesSet();
        return factory;
    }

    private static StringRedisTemplate template(LettuceConnectionFactory factory) {
        StringRedisTemplate template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        return template;
    }

    private static String ping(StringRedisTemplate template) {
        return template.execute((RedisCallback<String>) RedisConnection::ping);
    }

    private static long connectionsReceived(StringRedisTemplate template) {
        Properties stats = template.execute(
                (RedisCallback<Properties>) connection -> connection.serverCommands().info("stats"));
        return Long.parseLong(stats.getProperty(CONNECTIONS_RECEIVED));
    }

    private static int connectedClients(StringRedisTemplate template) {
        return clients(template).size();
    }

    private static List<RedisClientInfo> clients(StringRedisTemplate template) {
        return template.execute((RedisCallback<List<RedisClientInfo>>) connection ->
                connection.serverCommands().getClientList());
    }

    private static final class BlockedCommonPool implements AutoCloseable {

        private static final ForkJoinPool POOL = ForkJoinPool.commonPool();

        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger parked = new AtomicInteger();

        static BlockedCommonPool everyWorker() {
            assertThat(new CompletableFuture<Void>().defaultExecutor())
                    .as("an executor-less async stage runs on the common pool")
                    .isSameAs(POOL);
            BlockedCommonPool blocked = new BlockedCommonPool();
            boolean handedOver = false;
            try {
                while (blocked.parked.get() < Math.max(POOL.getParallelism(), POOL.getPoolSize())) {
                    int next = blocked.parked.get() + 1;
                    OwnThread.start(() -> POOL.execute(blocked::park));
                    Hang.until(() -> blocked.parked.get() == next, "a common-pool worker parking");
                }
                assertThat(blocked.parked.get())
                        .as("every common-pool worker is parked")
                        .isGreaterThanOrEqualTo(POOL.getPoolSize());
                handedOver = true;
                return blocked;
            } finally {
                if (!handedOver) {
                    blocked.close();
                }
            }
        }

        private void park() {
            parked.incrementAndGet();
            Hang.await(release, "the test releasing the common pool");
        }

        @Override
        public void close() {
            release.countDown();
        }
    }
}
