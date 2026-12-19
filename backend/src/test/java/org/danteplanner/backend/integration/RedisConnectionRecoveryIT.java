package org.danteplanner.backend.integration;

import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import eu.rekawek.toxiproxy.model.Toxic;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import java.util.Arrays;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.danteplanner.backend.shared.redis.RedisRole;
import org.danteplanner.backend.shared.redis.RedisRoleHealth;
import org.danteplanner.backend.shared.redis.RedisRoleProbe;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.auth.token.RevocationOutcome;
import org.danteplanner.backend.auth.token.TokenBlacklistService;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.shared.config.FrontendProperties;
import org.danteplanner.backend.shared.config.LoginRedirect;
import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.shared.sse.SsePublisher;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.ProbeRounds;
import org.danteplanner.backend.support.SseStream;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.toxiproxy.ToxiproxyContainer;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Recovery-after-restore acceptance tests for every Spring↔Redis connection.
 *
 * <p>{@code DegradationIT} proves the app degrades by operation while a Redis route is
 * severed; this suite proves the complementary contract — each connection <b>resumes
 * service on its own</b> once the route heals, without a pod restart:</p>
 *
 * <ul>
 *   <li><b>Auth blacklist</b>: fail-open is a security debt that must be repaid — a token
 *       blacklisted before the outage must be rejected again once auth Redis returns.</li>
 *   <li><b>SSE pub/sub</b>: the {@code RedisMessageListenerContainer} must re-subscribe
 *       after its subscription connection is severed, or cross-node fan-out silently dies
 *       until the pod restarts.</li>
 *   <li><b>Rate limiting</b>: the typed 503 an authentication endpoint answers during the
 *       outage must give way to normal request handling, not persist.</li>
 * </ul>
 *
 * <p>Self-contained harness per the {@code DegradationIT} precedent: the JVM-shared
 * containers of the causal harness are never toxic-ed. One dedicated Redis serves all
 * three roles behind three independently severable Toxiproxy routes. Recovery is
 * asynchronous by nature (Lettuce reconnects and the listener container's recovery loop
 * run on their own schedules), so outcomes are asserted through bounded polls on the
 * observed behavior — never a bare sleep-then-assert.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class RedisConnectionRecoveryIT {

    private static final String REDIS_IMAGE = "redis:7-alpine";
    private static final String TOXIPROXY_IMAGE = "ghcr.io/shopify/toxiproxy:2.5.0";

    private static final int REDIS_INTERNAL_PORT = 6379;
    private static final int MYSQL_INTERNAL_PORT = 3306;
    private static final String PRIMARY_ALIAS = "recovery-mysql-primary";
    private static final String DEDICATED_REDIS_ALIAS = "recovery-redis";

    private static final String AUTH_REDIS_PROXY_NAME = "recovery-app-to-auth-redis";
    private static final int AUTH_PROXY_LISTEN_PORT = 8666;
    private static final String RATE_LIMIT_REDIS_PROXY_NAME = "recovery-app-to-rate-limit-redis";
    private static final int RATE_LIMIT_PROXY_LISTEN_PORT = 8667;
    private static final String SSE_LOCAL_REDIS_PROXY_NAME = "recovery-app-to-sse-local-redis";
    private static final int SSE_LOCAL_PROXY_LISTEN_PORT = 8668;

    private static final String ROOT_USER = "root";
    private static final String REPL_USER = "repl";
    private static final String REPL_PASSWORD = "repl-pass";

    private static final long ONE_HOUR_MS = 3_600_000L;

    /** Minimal planner content that passes {@code PlannerContentValidator} (from DegradationIT). */

    private static final Network RECOVERY_NETWORK = Network.newNetwork();

    // Relaxed durability and no performance_schema: throwaway test databases need no
    // crash-safety, and GTID replication depends on neither fsync timing nor
    // performance_schema — the flags cut boot time and per-instance memory.
    static final MySQLContainer PRIMARY = new MySQLContainer(SharedMySqlContainerSupport.MYSQL_IMAGE)
            .withTmpFs(java.util.Map.of("/var/lib/mysql", "rw,size=512m"))
            .withNetwork(RECOVERY_NETWORK)
            .withNetworkAliases(PRIMARY_ALIAS)
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test")
            .withCommand(
                    "--server-id=1",
                    "--log-bin=mysql-bin",
                    "--binlog-format=ROW",
                    "--gtid-mode=ON",
                    "--session-track-gtids=OWN_GTID",
                    "--enforce-gtid-consistency=ON",
                    // The data directory is a tmpfs, so a large buffer pool caches RAM in
                    // RAM; a test database is a schema and a few hundred rows.
                    "--innodb-buffer-pool-size=64M",
                    "--innodb-flush-log-at-trx-commit=0",
                    "--innodb-doublewrite=0",
                    "--sync-binlog=0",
                    "--performance-schema=OFF",
                    "--skip-name-resolve");

    static final MySQLContainer REPLICA = new MySQLContainer(SharedMySqlContainerSupport.MYSQL_IMAGE)
            .withTmpFs(java.util.Map.of("/var/lib/mysql", "rw,size=512m"))
            .withNetwork(RECOVERY_NETWORK)
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test")
            .withCommand(
                    "--server-id=2",
                    "--log-bin=mysql-bin",
                    "--binlog-format=ROW",
                    "--gtid-mode=ON",
                    "--enforce-gtid-consistency=ON",
                    // The data directory is a tmpfs, so a large buffer pool caches RAM in
                    // RAM; a test database is a schema and a few hundred rows.
                    "--innodb-buffer-pool-size=64M",
                    "--innodb-flush-log-at-trx-commit=0",
                    "--innodb-doublewrite=0",
                    "--sync-binlog=0",
                    "--performance-schema=OFF",
                    "--skip-name-resolve");

    static final GenericContainer<?> DEDICATED_REDIS = new GenericContainer<>(
            DockerImageName.parse(REDIS_IMAGE))
            .withNetwork(RECOVERY_NETWORK)
            .withNetworkAliases(DEDICATED_REDIS_ALIAS)
            .withExposedPorts(REDIS_INTERNAL_PORT);

    static final ToxiproxyContainer RECOVERY_TOXIPROXY = new ToxiproxyContainer(TOXIPROXY_IMAGE)
            .withNetwork(RECOVERY_NETWORK);

    static final Proxy AUTH_REDIS_PROXY;

    static final Proxy RATE_LIMIT_REDIS_PROXY;

    static final Proxy SSE_LOCAL_REDIS_PROXY;

    static {
        PRIMARY.start();
        REPLICA.start();
        DEDICATED_REDIS.start();
        RECOVERY_TOXIPROXY.start();
        AUTH_REDIS_PROXY = createRedisProxy(AUTH_REDIS_PROXY_NAME, AUTH_PROXY_LISTEN_PORT);
        RATE_LIMIT_REDIS_PROXY = createRedisProxy(RATE_LIMIT_REDIS_PROXY_NAME, RATE_LIMIT_PROXY_LISTEN_PORT);
        SSE_LOCAL_REDIS_PROXY = createRedisProxy(SSE_LOCAL_REDIS_PROXY_NAME, SSE_LOCAL_PROXY_LISTEN_PORT);
        wireReplication(new JdbcTemplate(adminDataSource(PRIMARY)), new JdbcTemplate(adminDataSource(REPLICA)));
    }

    @Autowired
    private TokenBlacklistService tokenBlacklistService;

    @Autowired
    private SsePublisher ssePublisher;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    @LocalServerPort
    private int port;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private FrontendProperties frontendProperties;

    @Autowired
    private RedisRoleHealth roleHealth;

    @Autowired
    private RedisRoleProbe redisRoleProbe;

    @Autowired
    private RedisMessageListenerContainer sseRedisMessageListenerContainer;

    @DynamicPropertySource
    static void harnessProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> JdbcUrls.withSessionStateTracking(PRIMARY.getJdbcUrl()));
        registry.add("spring.datasource.username", PRIMARY::getUsername);
        registry.add("spring.datasource.password", PRIMARY::getPassword);
        registry.add("spring.flyway.url", PRIMARY::getJdbcUrl);
        registry.add("spring.flyway.user", PRIMARY::getUsername);
        registry.add("spring.flyway.password", PRIMARY::getPassword);

        registry.add("datasource.routing.enabled", () -> "true");
        registry.add("datasource.read-sources[0].name", () -> "seoul-replica");
        registry.add("datasource.read-sources[0].url", REPLICA::getJdbcUrl);
        registry.add("datasource.read-sources[0].username", REPLICA::getUsername);
        registry.add("datasource.read-sources[0].password", REPLICA::getPassword);
        registry.add("datasource.read-sources[1].name", () -> "primary");

        registry.add("redis.auth.host", RECOVERY_TOXIPROXY::getHost);
        registry.add("redis.auth.port", () -> RECOVERY_TOXIPROXY.getMappedPort(AUTH_PROXY_LISTEN_PORT));

        registry.add("redis.auth-local.host", RECOVERY_TOXIPROXY::getHost);
        registry.add("redis.auth-local.port", () -> RECOVERY_TOXIPROXY.getMappedPort(AUTH_PROXY_LISTEN_PORT));

        registry.add("redis.rate-limit.host", RECOVERY_TOXIPROXY::getHost);
        registry.add("redis.rate-limit.port", () -> RECOVERY_TOXIPROXY.getMappedPort(RATE_LIMIT_PROXY_LISTEN_PORT));

        registry.add("redis.sse-local.host", RECOVERY_TOXIPROXY::getHost);
        registry.add("redis.sse-local.port", () -> RECOVERY_TOXIPROXY.getMappedPort(SSE_LOCAL_PROXY_LISTEN_PORT));
    }

    @AfterAll
    static void stopHarness() {
        RECOVERY_TOXIPROXY.stop();
        DEDICATED_REDIS.stop();
        REPLICA.stop();
        PRIMARY.stop();
        RECOVERY_NETWORK.close();
    }

    @AfterEach
    void restoreAllRedisRoutes() throws IOException {
        for (Toxic toxic : AUTH_REDIS_PROXY.toxics().getAll()) {
            toxic.remove();
        }
        AUTH_REDIS_PROXY.enable();
        RATE_LIMIT_REDIS_PROXY.enable();
        SSE_LOCAL_REDIS_PROXY.enable();
        ProbeRounds.until(redisRoleProbe, () -> Arrays.stream(RedisRole.values()).allMatch(roleHealth::isAvailable),
                "the probe closing every role breaker once the routes are restored");
    }

    @Test
    void blacklistedToken_WhenAuthRedisRestored_IsRejectedAgain() throws IOException {
        String token = "recovery-blacklist-token-" + UUID.randomUUID();
        tokenBlacklistService.blacklistToken(token, new Date(System.currentTimeMillis() + ONE_HOUR_MS));
        assertThat(tokenBlacklistService.blacklistCheck(token))
                .as("precondition: the token is rejected while auth Redis is UP")
                .isEqualTo(RevocationOutcome.REVOKED);

        AUTH_REDIS_PROXY.toxics().timeout("recovery-auth-redis-cut", ToxicDirection.UPSTREAM, 0);
        assertThat(tokenBlacklistService.blacklistCheck(token))
                .as("fail-open during the outage: the check must not deny")
                .isEqualTo(RevocationOutcome.SKIPPED);

        for (Toxic toxic : AUTH_REDIS_PROXY.toxics().getAll()) {
            toxic.remove();
        }

        Hang.until(() -> tokenBlacklistService.blacklistCheck(token) == RevocationOutcome.REVOKED,
                "the fail-open window closing once auth Redis is reachable again: "
                        + "the blacklisted token is rejected without a pod restart");
    }

    @Test
    void sseFanout_WhenSubscriberConnectionRestored_ResubscribesAndDelivers() throws IOException {
        User user = TestDataFactory.createTestUser(userRepository, "recovery-sse-" + UUID.randomUUID() + "@example.com");
        Long userId = user.getId();
        try (SseStream stream = SseStream.user(port, AuthCookies.session(
                TestDataFactory.generateAccessToken(jwtTokenService, user), UUID.randomUUID()))) {
            assertResubscribes(stream, userId);
        }
    }

    private void assertResubscribes(SseStream stream, Long userId) throws IOException {
        ssePublisher.publishUserEvent(userId, SseEventType.COMMENT_ADDED, "recovery-warmup",
                Map.of("id", "recovery-warmup"));
        stream.next("comment:added", data -> data.contains("recovery-warmup"));

        SSE_LOCAL_REDIS_PROXY.disable();
        SSE_LOCAL_REDIS_PROXY.enable();

        // The listener container's recovery loop re-subscribes on its own schedule, and only
        // events published AFTER the re-subscription are delivered — so publish fresh events
        // until one arrives.
        AtomicInteger attempts = new AtomicInteger();
        Hang.until(() -> {
            String attempt = "recovery-attempt-" + attempts.getAndIncrement();
            ssePublisher.publishUserEvent(userId, SseEventType.COMMENT_ADDED, attempt, Map.of("id", attempt));
            return stream.received("comment:added", data -> data.contains("recovery-attempt-"));
        }, "cross-node fan-out self-healing after a severed subscriber connection: "
                + "a dead subscription until pod restart silently disables multi-device sync");
    }

    @Test
    void sseFanout_WhenTheSubscriptionCannotBeMade_KeepsThePodReadyAndIsRestoredByTheProbe() throws Exception {
        User user = TestDataFactory.createTestUser(userRepository, "recovery-sse-probe-" + UUID.randomUUID() + "@example.com");
        Long userId = user.getId();
        try (SseStream stream = SseStream.user(port, AuthCookies.session(
                TestDataFactory.generateAccessToken(jwtTokenService, user), UUID.randomUUID()));
                HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            ssePublisher.publishUserEvent(userId, SseEventType.COMMENT_ADDED, "recovery-probe-warmup",
                    Map.of("id", "recovery-probe-warmup"));
            stream.next("comment:added", data -> data.contains("recovery-probe-warmup"));

            SSE_LOCAL_REDIS_PROXY.disable();
            sseRedisMessageListenerContainer.stop();
            ProbeRounds.until(redisRoleProbe, () -> !roleHealth.isAvailable(RedisRole.SSE_LOCAL),
                    "the probe opening sse-local while the subscription cannot be made");
            assertThat(sseRedisMessageListenerContainer.isListening()).isFalse();

            assertHealthGroupUp(http, "readiness");
            assertHealthGroupUp(http, "liveness");

            SSE_LOCAL_REDIS_PROXY.enable();
            ProbeRounds.until(redisRoleProbe, () -> sseRedisMessageListenerContainer.isListening()
                            && roleHealth.isAvailable(RedisRole.SSE_LOCAL),
                    "the probe subscribing again and closing sse-local once the route is restored");
            AtomicInteger attempts = new AtomicInteger();
            Hang.until(() -> {
                String attempt = "recovery-probe-attempt-" + attempts.getAndIncrement();
                ssePublisher.publishUserEvent(userId, SseEventType.COMMENT_ADDED, attempt, Map.of("id", attempt));
                return stream.received("comment:added", data -> data.contains("recovery-probe-attempt-"));
            }, "an event published after the probe restored the subscription reaching the stream");
        }
    }

    private void assertHealthGroupUp(HttpClient http, String group) throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + "/actuator/health/" + group)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s answered %s", group, response.body()).isEqualTo(HttpStatus.OK.value());
        assertThat(response.body()).as(group).contains("\"status\":\"UP\"");
    }

    @Test
    void oauthCallback_WhenRateLimitRedisRestored_StopsRedirectingToLoginUnavailable() throws Exception {
        String unavailable = frontendProperties.getUrl() + LoginRedirect.UNAVAILABLE;
        RATE_LIMIT_REDIS_PROXY.disable();

        mockMvc.perform(get("/api/auth/google/callback").param("code", "any").param("state", "any"))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, unavailable));

        RATE_LIMIT_REDIS_PROXY.enable();

        ProbeRounds.until(redisRoleProbe, () -> {
            try {
                MockHttpServletResponse response = mockMvc.perform(get("/api/auth/google/callback")
                                .param("code", "any").param("state", "any"))
                        .andReturn().getResponse();
                return response.getStatus() == HttpStatus.FOUND.value()
                        && !unavailable.equals(response.getHeader(HttpHeaders.LOCATION));
            } catch (Exception e) {
                return false;
            }
        }, "the OAuth callback redirecting again once rate-limit Redis is reachable");
    }

    private static Proxy createRedisProxy(String name, int listenPort) {
        try {
            ToxiproxyClient client = new ToxiproxyClient(
                    RECOVERY_TOXIPROXY.getHost(), RECOVERY_TOXIPROXY.getControlPort());
            return client.createProxy(
                    name,
                    "0.0.0.0:" + listenPort,
                    DEDICATED_REDIS_ALIAS + ":" + REDIS_INTERNAL_PORT);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create Toxiproxy route " + name, e);
        }
    }

    private static void wireReplication(JdbcTemplate primary, JdbcTemplate replica) {
        primary.execute("CREATE USER IF NOT EXISTS '" + REPL_USER + "'@'%' "
                + "IDENTIFIED BY '" + REPL_PASSWORD + "'");
        primary.execute("GRANT REPLICATION SLAVE ON *.* TO '" + REPL_USER + "'@'%'");
        primary.execute("FLUSH PRIVILEGES");

        String primaryGtid = primary.queryForObject("SELECT @@GLOBAL.gtid_executed", String.class);

        replica.execute("STOP REPLICA");
        replica.execute("RESET REPLICA ALL");
        replica.execute("RESET BINARY LOGS AND GTIDS");
        if (primaryGtid != null && !primaryGtid.isBlank()) {
            replica.execute("SET GLOBAL gtid_purged = '" + primaryGtid.replaceAll("\\s+", "") + "'");
        }
        replica.execute("CHANGE REPLICATION SOURCE TO "
                + "SOURCE_HOST='" + PRIMARY_ALIAS + "', "
                + "SOURCE_PORT=" + MYSQL_INTERNAL_PORT + ", "
                + "SOURCE_USER='" + REPL_USER + "', "
                + "SOURCE_PASSWORD='" + REPL_PASSWORD + "', "
                + "SOURCE_SSL=1, "
                + "SOURCE_AUTO_POSITION=1");
        replica.execute("START REPLICA");
    }

    private static DataSource adminDataSource(MySQLContainer container) {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource();
        dataSource.setDriverClassName(container.getDriverClassName());
        dataSource.setUrl(container.getJdbcUrl());
        dataSource.setUsername(ROOT_USER);
        dataSource.setPassword(container.getPassword());
        dataSource.setSuppressClose(true);
        return dataSource;
    }
}
