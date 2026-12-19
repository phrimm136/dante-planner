package org.danteplanner.backend.integration;

import tools.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import eu.rekawek.toxiproxy.model.Toxic;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.auth.token.RevocationOutcome;
import org.danteplanner.backend.auth.token.TokenBlacklistService;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.planner.dto.UpsertPlannerRequest;
import org.danteplanner.backend.planner.scheduler.ViewFlushBatchCleanupJob;
import org.danteplanner.backend.shared.config.FrontendProperties;
import org.danteplanner.backend.shared.config.LoginRedirect;
import org.danteplanner.backend.shared.gtid.GtidCapturingDataSource;
import org.danteplanner.backend.shared.ratelimit.ChargeKey;
import org.danteplanner.backend.shared.ratelimit.RateLimitPolicy;
import org.danteplanner.backend.shared.ratelimit.RateLimitService;
import org.danteplanner.backend.shared.redis.RedisRole;
import org.danteplanner.backend.shared.redis.RedisRoleHealth;
import org.danteplanner.backend.shared.redis.RedisRoleProbe;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.ProbeRounds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.support.UpsertRequests;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.toxiproxy.ToxiproxyContainer;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Degradation-by-operation acceptance tests. Two contracts share one self-contained harness:
 *
 * <ul>
 *   <li><b>Fail-open ladder</b>: with the app's auth Redis path cut, a blacklist
 *       check still returns cleanly (fail-open) and increments {@code blacklist_check_skipped_total},
 *       and a token blacklisted while auth Redis was UP survives an AOF reload ({@code DEBUG LOADAOF}).</li>
 *   <li><b>Typed write degradation + health semantics</b>: with the app's WRITE
 *       (primary) datasource severed by disabling its Toxiproxy proxy while the READ (replica)
 *       datasource stays healthy, readiness stays UP, an HTTP write returns {@code WRITE_TEMPORARILY_UNAVAILABLE}
 *       (503), and a list read still serves from the replica — degrade by operation, not by service.</li>
 * </ul>
 *
 * <p><b>Isolation:</b> DegradationIT does NOT extend {@link CausalHarnessSupport}; it
 * stands up its own self-contained harness — a MySQL primary/replica GTID pair plus a dedicated auth
 * Redis ({@code --appendonly yes --appendfsync always --enable-debug-command local}) behind a
 * dedicated Toxiproxy — so the JVM-shared containers of the causal harness are never toxic-ed,
 * stopped, or AOF-corrupted for sibling ITs. The GTID recipe (primary/replica binlog args,
 * app→primary DB proxy, {@code wireReplication}) is copied from {@link CausalHarnessSupport} rather
 * than inherited, to keep this harness's toxics off the shared containers.</p>
 *
 * <p>Determinism: every cut is asserted through the observed outcome and the Toxiproxy
 * control API, never a wall-clock timeout — the primary write path fails within Hikari's
 * production connection-timeout (a production constant, not a test timing window), and replication
 * readiness is gated by {@link ReplicationControl#awaitCaughtUp()}; {@code appendfsync always}
 * makes the AOF replay deterministic. No assertion waits on a sleep; teardown polls for the
 * Lettuce clients to reconnect, which they do on their own backoff rather than on next call.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Tag("containerized")
@Import({TestConfig.class, PlannerSeeds.Config.class, DegradationIT.HarnessDataSourceConfig.class})
class DegradationIT {

    private static final String REDIS_IMAGE = "redis:7-alpine";
    private static final int REDIS_INTERNAL_PORT = 6379;
    private static final String DEDICATED_AUTH_REDIS_ALIAS = "degradation-auth-redis";
    private static final int PROXY_LISTEN_PORT = 8666;

    private static final String PRIMARY_ALIAS = "degradation-mysql-primary";
    private static final int MYSQL_INTERNAL_PORT = 3306;
    private static final String PRIMARY_DB_PROXY_NAME = "degradation-app-to-primary";
    private static final int PRIMARY_DB_PROXY_LISTEN_PORT = 8667;
    private static final String RATE_LIMIT_REDIS_PROXY_NAME = "degradation-app-to-rate-limit-redis";
    private static final int RATE_LIMIT_PROXY_LISTEN_PORT = 8668;

    /** A killed socket fails on the first packet, so the retries cost milliseconds, not waiting. */
    private static final int CONNECTION_PROBE_ATTEMPTS = 20;

    private static final String ROOT_USER = "root";
    private static final String REPL_USER = "repl";
    private static final String REPL_PASSWORD = "repl-pass";

    private static final String TOXIPROXY_IMAGE = "ghcr.io/shopify/toxiproxy:2.5.0";

    private static final String COUNTER_NAME = "blacklist_check_skipped_total";
    private static final String RATE_LIMIT_SKIP_COUNTER_NAME = "rate_limit.charge_skipped";
    private static final String VIEW_RECORD_FAILED_COUNTER_NAME = "views.record.failed";
    private static final long ONE_HOUR_MS = 3_600_000L;

    /**
     * Wall-clock bounds for the blackholed write: the floor separates a genuine hang from an
     * instant refusal; the ceiling allows the JDBC socketTimeout plus generous pool/validation
     * headroom without letting the request hang unbounded.
     */
    private static final long BLACKHOLE_WRITE_FAILURE_FLOOR_MS = 1_000;
    private static final long BLACKHOLE_WRITE_FAILURE_CEILING_MS = 25_000;

    private static final Network DEGRADATION_NETWORK = Network.newNetwork();

    // Relaxed durability and no performance_schema: throwaway test databases need no
    // crash-safety, and GTID replication depends on neither fsync timing nor
    // performance_schema — the flags cut boot time and per-instance memory.
    static final MySQLContainer PRIMARY = new MySQLContainer(SharedMySqlContainerSupport.MYSQL_IMAGE)
            .withTmpFs(java.util.Map.of("/var/lib/mysql", "rw,size=512m"))
            .withNetwork(DEGRADATION_NETWORK)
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
            .withNetwork(DEGRADATION_NETWORK)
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

    static final GenericContainer<?> DEDICATED_AUTH_REDIS = new GenericContainer<>(
            DockerImageName.parse(REDIS_IMAGE))
            .withNetwork(DEGRADATION_NETWORK)
            .withNetworkAliases(DEDICATED_AUTH_REDIS_ALIAS)
            .withExposedPorts(REDIS_INTERNAL_PORT)
            .withCommand(
                    "redis-server",
                    "--appendonly", "yes",
                    "--appendfsync", "always",
                    "--enable-debug-command", "local");

    static final ToxiproxyContainer DEGRADATION_TOXIPROXY = new ToxiproxyContainer(TOXIPROXY_IMAGE)
            .withNetwork(DEGRADATION_NETWORK);

    static final Proxy AUTH_REDIS_PROXY;

    static final Proxy PRIMARY_DB_PROXY;

    static final Proxy RATE_LIMIT_REDIS_PROXY;

    static {
        PRIMARY.start();
        REPLICA.start();
        DEDICATED_AUTH_REDIS.start();
        DEGRADATION_TOXIPROXY.start();
        AUTH_REDIS_PROXY = createAuthRedisProxy();
        PRIMARY_DB_PROXY = createPrimaryDbProxy();
        RATE_LIMIT_REDIS_PROXY = createRateLimitRedisProxy();
        wireReplication(new JdbcTemplate(adminDataSource(PRIMARY)), new JdbcTemplate(adminDataSource(REPLICA)));
    }

    @Autowired
    private TokenBlacklistService tokenBlacklistService;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    @Qualifier("authRedisConnectionFactory")
    private LettuceConnectionFactory authRedisConnectionFactory;

    @Autowired
    private RateLimitService rateLimitService;

    @Autowired
    private RedisRoleHealth roleHealth;

    @Autowired
    private RedisRoleProbe redisRoleProbe;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private FrontendProperties frontendProperties;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private DataSource appDataSource;

    @Autowired
    @Qualifier("degradationPrimaryJdbcTemplate")
    private JdbcTemplate degradationPrimaryJdbcTemplate;

    @Autowired
    @Qualifier("degradationReplicaJdbcTemplate")
    private JdbcTemplate degradationReplicaJdbcTemplate;

    @Autowired
    private ViewFlushBatchCleanupJob viewFlushBatchCleanupJob;

    @DynamicPropertySource
    static void harnessProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> JdbcUrls.withSessionStateTracking(primaryUrlThroughProxy()));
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

        registry.add("redis.auth.host", DEGRADATION_TOXIPROXY::getHost);
        registry.add("redis.auth.port", () -> DEGRADATION_TOXIPROXY.getMappedPort(PROXY_LISTEN_PORT));

        registry.add("redis.auth-local.host", DEGRADATION_TOXIPROXY::getHost);
        registry.add("redis.auth-local.port", () -> DEGRADATION_TOXIPROXY.getMappedPort(PROXY_LISTEN_PORT));

        registry.add("redis.rate-limit.host", DEGRADATION_TOXIPROXY::getHost);
        registry.add("redis.rate-limit.port", () -> DEGRADATION_TOXIPROXY.getMappedPort(RATE_LIMIT_PROXY_LISTEN_PORT));
    }

    // Production's JDBC URL carries these (application-prod.properties, DB_CONNECT_TIMEOUT_MS /
    // DB_SOCKET_TIMEOUT_MS defaults). The driver's own defaults are infinite, so without them a
    // blackholed primary would hang a request forever instead of failing within the bound the
    // blackhole test asserts.
    private static final long JDBC_CONNECT_TIMEOUT_MS = 10_000;
    private static final long JDBC_SOCKET_TIMEOUT_MS = 10_000;

    private static String primaryUrlThroughProxy() {
        return "jdbc:mysql://" + DEGRADATION_TOXIPROXY.getHost() + ":"
                + DEGRADATION_TOXIPROXY.getMappedPort(PRIMARY_DB_PROXY_LISTEN_PORT) + "/testdb"
                + "?connectTimeout=" + JDBC_CONNECT_TIMEOUT_MS
                + "&socketTimeout=" + JDBC_SOCKET_TIMEOUT_MS;
    }

    @AfterAll
    static void stopHarness() {
        DEGRADATION_TOXIPROXY.stop();
        DEDICATED_AUTH_REDIS.stop();
        REPLICA.stop();
        PRIMARY.stop();
        DEGRADATION_NETWORK.close();
    }

    @BeforeEach
    void verifyDedicatedAuthRedisWiring() {
        assertThat(authRedisConnectionFactory.getPort())
                .as("the app must talk to the dedicated Toxiproxy in front of the "
                        + "dedicated AOF auth Redis, not any shared Redis")
                .isEqualTo(DEGRADATION_TOXIPROXY.getMappedPort(PROXY_LISTEN_PORT));
    }

    @AfterEach
    void restoreDegradationPaths() throws IOException, SQLException {
        for (Toxic toxic : AUTH_REDIS_PROXY.toxics().getAll()) {
            toxic.remove();
        }
        for (Toxic toxic : PRIMARY_DB_PROXY.toxics().getAll()) {
            toxic.remove();
        }
        PRIMARY_DB_PROXY.enable();
        evictPooledPrimaryConnections();
        awaitLivePooledConnections();
        for (Toxic toxic : RATE_LIMIT_REDIS_PROXY.toxics().getAll()) {
            toxic.remove();
        }
        RATE_LIMIT_REDIS_PROXY.enable();
        awaitLiveAuthRedis();
        awaitLiveRateLimitRedis();
        ProbeRounds.until(redisRoleProbe, () -> roleHealth.isAvailable(RedisRole.AUTH)
                && roleHealth.isAvailable(RedisRole.AUTH_LOCAL)
                && roleHealth.isAvailable(RedisRole.RATE_LIMIT), "the probe closing the cut roles' breakers");
    }

    /**
     * Pings the auth Redis until it answers.
     *
     * <p>The blacklist read fails open, so a connection the cut killed does not raise here — it
     * quietly reports every token as clean, and the next test asserting that a blacklisted token
     * stays rejected fails on an outage it never asked for.</p>
     */
    private void awaitLiveAuthRedis() {
        authRedisConnectionFactory.resetConnection();
        Hang.until(this::authRedisAnswers, "the auth Redis coming back after the cut");
    }

    private boolean authRedisAnswers() {
        try (RedisConnection connection = authRedisConnectionFactory.getConnection()) {
            connection.ping();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Charges a throwaway bucket until the limiter answers.
     *
     * <p>Re-enabling the proxy restores the route, but bucket4j's proxy manager holds a Lettuce
     * connection the cut killed, and only a round of the Redis role probe connects it again. Until
     * it does, the next test's first rate-limited request skips its charge or, on an authentication
     * endpoint, degrades to 503. The subject comes from a sequence, so no probe ever drains a bucket
     * a test uses.</p>
     */
    private void awaitLiveRateLimitRedis() {
        ProbeRounds.until(redisRoleProbe, this::rateLimiterAnswers, "the rate limiter coming back after the cut");
    }

    private boolean rateLimiterAnswers() {
        try {
            rateLimitService.charge(RateLimitPolicy.CRUD,
                    ChargeKey.User.parse(RateLimitPolicy.CRUD, TestDataFactory.nextUserId(), "degradation-probe"));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Probes every pooled target until it answers, evicting again between attempts.
     *
     * <p>Re-enabling the proxy restores the route but not instantly, so a connection the pool
     * refills inside that window is half-open while eviction has already run. The next test then
     * draws it and its first statement dies on a socket the cut killed.</p>
     */
    private void awaitLivePooledConnections() throws SQLException {
        for (DataSource target : resolvedTargets(appDataSource)) {
            DataAccessException unreachable = null;
            for (int attempt = 0; attempt < CONNECTION_PROBE_ATTEMPTS; attempt++) {
                try {
                    new JdbcTemplate(target).queryForObject("SELECT 1", Integer.class);
                    unreachable = null;
                    break;
                } catch (DataAccessException e) {
                    unreachable = e;
                    evictPooledPrimaryConnections();
                }
            }
            if (unreachable != null) {
                throw new IllegalStateException(
                        "a pooled connection never recovered from the cut", unreachable);
            }
        }
    }

    /**
     * Disabling the proxy closes every established connection, and re-enabling it only restores the
     * route for new ones. Hikari skips {@code isValid()} inside its 500 ms alive-bypass window, so
     * without this the next test can be handed a dead socket and fail with {@code EOFException} on
     * its first statement.
     */
    private void evictPooledPrimaryConnections() throws SQLException {
        for (DataSource target : resolvedTargets(appDataSource)) {
            if (target instanceof HikariDataSource hikari && hikari.isRunning()) {
                hikari.getHikariPoolMXBean().softEvictConnections();
            }
        }
    }

    /**
     * Descends to the pools themselves. Probing the injected datasource instead would route rather
     * than reach a pool: the routing key is resolved from the transaction, and there is none here.
     */
    private static List<DataSource> resolvedTargets(DataSource dataSource) throws SQLException {
        if (dataSource instanceof LazyConnectionDataSourceProxy lazy) {
            return resolvedTargets(lazy.getTargetDataSource());
        }
        if (dataSource instanceof GtidCapturingDataSource capturing) {
            return List.of(capturing.unwrap(HikariDataSource.class));
        }
        if (dataSource instanceof AbstractRoutingDataSource routing) {
            List<DataSource> targets = new ArrayList<>();
            for (DataSource resolved : routing.getResolvedDataSources().values()) {
                targets.addAll(resolvedTargets(resolved));
            }
            return List.copyOf(targets);
        }
        return List.of(dataSource);
    }

    @Test
    void blacklistCheck_WhenAuthRedisUnreachable_FailsOpenAndIncrementsSkipCounter() throws IOException {
        String token = "degradation-fail-open-token";

        double before = skipCounterValue();
        cutAuthRedis();

        RevocationOutcome blacklisted = tokenBlacklistService.blacklistCheck(token);
        double after = skipCounterValue();

        assertThat(blacklisted)
                .as("fail-open: an unrevoked token must not be denied when auth Redis is unreachable")
                .isEqualTo(RevocationOutcome.SKIPPED);
        assertThat(after - before)
                .as("fail-open must increment " + COUNTER_NAME)
                .isEqualTo(1.0);
    }

    @Test
    void blacklistedToken_WhenAuthRedisReloadsFromAof_StaysRejected() {
        String token = "degradation-aof-replay-token";
        Date expiry = new Date(System.currentTimeMillis() + ONE_HOUR_MS);

        tokenBlacklistService.blacklistToken(token, expiry);
        assertThat(tokenBlacklistService.blacklistCheck(token))
                .as("precondition: the token is rejected while auth Redis is UP")
                .isEqualTo(RevocationOutcome.REVOKED);

        reloadAuthRedisFromAof();

        assertThat(tokenBlacklistService.blacklistCheck(token))
                .as("AOF-replay integrity: the blacklist entry must survive DEBUG LOADAOF and stay rejected")
                .isEqualTo(RevocationOutcome.REVOKED);
    }

    /**
     * With the primary write path severed (Toxiproxy timeout toxic) and the replica read path
     * healthy, the app degrades by operation, not by service — readiness stays UP, an HTTP write
     * returns a typed {@code WRITE_TEMPORARILY_UNAVAILABLE}, and a list read still serves from the
     * replica. A row is seeded (write while healthy) and replication is caught up before the cut so
     * the post-cut read has data; the read carries only the auth cookie (never the write's GTID gate
     * cookie) so {@code @Transactional(readOnly=true)} routes to the healthy replica.
     */
    @Test
    void primaryDbCut_WhenWriteAttempted_ReturnsWriteTemporarilyUnavailableWhileReadsServe() throws Exception {
        MarkerSourceBreakers.assertClosed(roleHealth,
                "precondition: a marker breaker left open by an earlier auth Redis cut makes the guard skip the replica");
        User author = TestDataFactory.createTestUser(
                userRepository, "degradation-inv5-" + UUID.randomUUID() + "@example.com");
        Cookie auth = AuthCookies.accessToken(
                TestDataFactory.generateAccessToken(jwtTokenService, author));
        Cookie device = AuthCookies.freshDeviceId();
        UUID seedPlannerId = UUID.randomUUID();

        mockMvc.perform(put("/api/planner/md/" + seedPlannerId).with(withAllowedOrigin())
                        .cookie(auth, device)
                        .contentType(APPLICATION_JSON)
                        .content(upsertBody(seedPlannerId, "degradation-inv5-seed")))
                .andExpect(status().is2xxSuccessful());

        ReplicationControl replicationControl =
                new ReplicationControl(degradationPrimaryJdbcTemplate, degradationReplicaJdbcTemplate);
        replicationControl.awaitCaughtUp();

        cutPrimaryDb();

        mockMvc.perform(get("/api/planner/md").cookie(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isNotEmpty());

        UUID writePlannerId = UUID.randomUUID();
        mockMvc.perform(put("/api/planner/md/" + writePlannerId).with(withAllowedOrigin())
                        .cookie(auth, device)
                        .contentType(APPLICATION_JSON)
                        .content(upsertBody(writePlannerId, "degradation-inv5-blocked-write")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("WRITE_TEMPORARILY_UNAVAILABLE"));

        MvcResult readiness = mockMvc.perform(get("/actuator/health/readiness").cookie(auth))
                .andReturn();
        assertThat(readiness.getResponse().getStatus())
                .as("a primary-DB outage must NEVER flip readiness: /actuator/health/readiness stays 200")
                .isEqualTo(200);
        assertThat(readiness.getResponse().getContentAsString())
                .as("readiness status must be UP during a primary-DB outage")
                .contains("UP");
    }

    /**
     * With the primary blackholed — {@code timeout} toxics hold every connection open and forward
     * nothing, so a connect hangs rather than refuses — a write must fail typed within the JDBC
     * timeout budget while reads keep serving 200 from the healthy replica. Severing the route
     * instead, so connections are refused, fails in milliseconds and exercises no timeout at all,
     * which is why this case is driven separately. The wall-clock floor proves the cut really hung;
     * the ceiling proves no request outlives the connectTimeout/socketTimeout the production url
     * carries.
     */
    @Test
    void writeHangReadsSurvive_WhenPrimaryBlackholed_WriteFails503WithinTimeoutWhileReadStillServes()
            throws Exception {
        MarkerSourceBreakers.assertClosed(roleHealth,
                "precondition: a marker breaker left open by an earlier auth Redis cut makes the guard skip the replica");
        User author = TestDataFactory.createTestUser(
                userRepository, "degradation-blackhole-" + UUID.randomUUID() + "@example.com");
        Cookie auth = AuthCookies.accessToken(
                TestDataFactory.generateAccessToken(jwtTokenService, author));
        Cookie device = AuthCookies.freshDeviceId();
        UUID seedPlannerId = UUID.randomUUID();

        mockMvc.perform(put("/api/planner/md/" + seedPlannerId).with(withAllowedOrigin())
                        .cookie(auth, device)
                        .contentType(APPLICATION_JSON)
                        .content(upsertBody(seedPlannerId, "degradation-blackhole-seed")))
                .andExpect(status().is2xxSuccessful());

        new ReplicationControl(degradationPrimaryJdbcTemplate, degradationReplicaJdbcTemplate)
                .awaitCaughtUp();

        blackholePrimaryDb();
        try {
            long startNanos = System.nanoTime();
            UUID writePlannerId = UUID.randomUUID();
            mockMvc.perform(put("/api/planner/md/" + writePlannerId).with(withAllowedOrigin())
                            .cookie(auth, device)
                            .contentType(APPLICATION_JSON)
                            .content(upsertBody(writePlannerId, "degradation-blackhole-write")))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("WRITE_TEMPORARILY_UNAVAILABLE"));
            long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000;

            assertThat(elapsedMillis)
                    .as("a blackholed primary must hold the write until a timeout fires — "
                            + "sub-second failure means the connection was refused, not hung")
                    .isGreaterThan(BLACKHOLE_WRITE_FAILURE_FLOOR_MS);
            assertThat(elapsedMillis)
                    .as("the write must fail within the JDBC timeout budget (socketTimeout %sms "
                            + "plus pool headroom), not hang open", JDBC_SOCKET_TIMEOUT_MS)
                    .isLessThan(BLACKHOLE_WRITE_FAILURE_CEILING_MS);

            mockMvc.perform(get("/api/planner/md").cookie(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content").isNotEmpty());
        } finally {
            for (Toxic toxic : PRIMARY_DB_PROXY.toxics().getAll()) {
                toxic.remove();
            }
        }
    }

    @Test
    void rateLimitRedisCut_WhenCrudWriteCalled_ProceedsAndCountsTheSkippedCharge() throws Exception {
        User author = TestDataFactory.createTestUser(
                userRepository, "degradation-f2-" + UUID.randomUUID() + "@example.com");
        Cookie auth = AuthCookies.accessToken(
                TestDataFactory.generateAccessToken(jwtTokenService, author));
        Cookie device = AuthCookies.freshDeviceId();
        UUID plannerId = UUID.randomUUID();
        double before = rateLimitSkipCount(RateLimitPolicy.CRUD);

        cutRateLimitRedis();

        mockMvc.perform(put("/api/planner/md/" + plannerId).with(withAllowedOrigin())
                        .cookie(auth, device)
                        .contentType(APPLICATION_JSON)
                        .content(upsertBody(plannerId, "degradation-f2-unmetered-during-ratelimit-outage")))
                .andExpect(status().isCreated());

        assertThat(rateLimitSkipCount(RateLimitPolicy.CRUD) - before).isEqualTo(1.0);
    }

    @Test
    void rateLimitRedisCut_WhenPublishedListRead_ServesAndCountsTheSkippedCharge() throws Exception {
        double before = rateLimitSkipCount(RateLimitPolicy.PUBLIC_READ);

        cutRateLimitRedis();

        mockMvc.perform(get("/api/planner/md/published"))
                .andExpect(status().isOk());

        assertThat(rateLimitSkipCount(RateLimitPolicy.PUBLIC_READ) - before).isEqualTo(1.0);
    }

    @Test
    void rateLimitRedisCut_WhenOAuthCallbackCalled_RedirectsToLoginUnavailable() throws Exception {
        cutRateLimitRedis();

        mockMvc.perform(get("/api/auth/google/callback").param("code", "any").param("state", "any"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", frontendProperties.getUrl() + LoginRedirect.UNAVAILABLE));
    }

    @Test
    void viewCount_WhenAuthRedisUnreachable_Returns204AndCountsTheFailure() throws Exception {
        User author = TestDataFactory.createTestUser(
                userRepository, "degradation-views-" + UUID.randomUUID() + "@example.com");
        UUID plannerId = TestDataFactory.createTestPlanner(plannerSeeds, author, true).id();
        new ReplicationControl(degradationPrimaryJdbcTemplate, degradationReplicaJdbcTemplate)
                .awaitCaughtUp();
        double before = viewRecordFailedCount();

        cutAuthRedis();

        mockMvc.perform(post("/api/planner/md/published/{id}/viewcount", plannerId).with(withAllowedOrigin())
                        .cookie(AuthCookies.freshDeviceId()))
                .andExpect(status().isNoContent());

        assertThat(viewRecordFailedCount() - before).isEqualTo(1.0);
    }

    @Test
    void restoreDegradationPaths_WhenAuthRedisCutOpenedTheMarkerBreakers_LeavesThemClosed()
            throws IOException, SQLException {
        cutAuthRedis();
        MarkerSourceBreakers.awaitOpen(redisRoleProbe, roleHealth);

        restoreDegradationPaths();

        MarkerSourceBreakers.assertClosed(roleHealth,
                "the next test reads through the freshness guard, which skips the replica while a marker breaker is open");
    }

    @Test
    void cleanupAppliedBatches_WhenAuthRedisIsUnreachable_DeletesNothing() throws IOException {
        String batchId = UUID.randomUUID().toString();
        degradationPrimaryJdbcTemplate.update(
                "INSERT INTO view_flush_batches (batch_id, applied_at) VALUES (UUID_TO_BIN(?), CURRENT_TIMESTAMP(6))",
                batchId);
        degradationPrimaryJdbcTemplate.update(
                "UPDATE view_flush_batches SET applied_at = ? WHERE batch_id = UUID_TO_BIN(?)",
                Timestamp.from(Instant.now().minus(30, ChronoUnit.DAYS)), batchId);

        cutAuthRedis();

        assertThatCode(viewFlushBatchCleanupJob::cleanupAppliedBatches).doesNotThrowAnyException();
        assertThat(degradationPrimaryJdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM view_flush_batches WHERE batch_id = UUID_TO_BIN(?)", Integer.class, batchId))
                .isEqualTo(1);
    }

    private double viewRecordFailedCount() {
        Counter counter = meterRegistry.find(VIEW_RECORD_FAILED_COUNTER_NAME).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private double rateLimitSkipCount(RateLimitPolicy policy) {
        Counter counter = meterRegistry.find(RATE_LIMIT_SKIP_COUNTER_NAME).tag("policy", policy.name()).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private double skipCounterValue() {
        Counter counter = meterRegistry.find(COUNTER_NAME).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private void cutAuthRedis() throws IOException {
        AUTH_REDIS_PROXY.toxics().timeout("auth-redis-cut", ToxicDirection.UPSTREAM, 0);
    }

    private void cutPrimaryDb() throws IOException {
        PRIMARY_DB_PROXY.disable();
    }

    /**
     * Blackholes the app→primary path: the proxy keeps ACCEPTING connections but {@code timeout}
     * toxics (0 = never close) swallow all data in both directions, so the MySQL handshake and
     * every in-flight command hang instead of being refused — a peering loss, not a downed host.
     */
    private void blackholePrimaryDb() throws IOException {
        PRIMARY_DB_PROXY.toxics().timeout("primary-blackhole-upstream", ToxicDirection.UPSTREAM, 0);
        PRIMARY_DB_PROXY.toxics().timeout("primary-blackhole-downstream", ToxicDirection.DOWNSTREAM, 0);
    }

    private void cutRateLimitRedis() throws IOException {
        RATE_LIMIT_REDIS_PROXY.disable();
    }

    private String upsertBody(UUID id, String title) throws IOException {
        UpsertPlannerRequest request = UpsertRequests.draft().id(id.toString()).title(title).build();
        return objectMapper.writeValueAsString(request);
    }

    private void reloadAuthRedisFromAof() {
        try {
            Container.ExecResult result =
                    DEDICATED_AUTH_REDIS.execInContainer("redis-cli", "DEBUG", "LOADAOF");
            assertThat(result.getStdout().trim())
                    .as("DEBUG LOADAOF (loopback = local, per --enable-debug-command local) "
                            + "must reload the dedicated auth Redis from its AOF")
                    .contains("OK");
        } catch (IOException | InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Failed to issue DEBUG LOADAOF on the dedicated auth Redis", e);
        }
    }

    private static Proxy createAuthRedisProxy() {
        try {
            ToxiproxyClient client = new ToxiproxyClient(
                    DEGRADATION_TOXIPROXY.getHost(), DEGRADATION_TOXIPROXY.getControlPort());
            return client.createProxy(
                    DEDICATED_AUTH_REDIS_ALIAS,
                    "0.0.0.0:" + PROXY_LISTEN_PORT,
                    DEDICATED_AUTH_REDIS_ALIAS + ":" + REDIS_INTERNAL_PORT);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create the dedicated auth-Redis Toxiproxy proxy", e);
        }
    }

    private static Proxy createPrimaryDbProxy() {
        try {
            ToxiproxyClient client = new ToxiproxyClient(
                    DEGRADATION_TOXIPROXY.getHost(), DEGRADATION_TOXIPROXY.getControlPort());
            return client.createProxy(
                    PRIMARY_DB_PROXY_NAME,
                    "0.0.0.0:" + PRIMARY_DB_PROXY_LISTEN_PORT,
                    PRIMARY_ALIAS + ":" + MYSQL_INTERNAL_PORT);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create the app→primary DB Toxiproxy proxy", e);
        }
    }

    private static Proxy createRateLimitRedisProxy() {
        try {
            ToxiproxyClient client = new ToxiproxyClient(
                    DEGRADATION_TOXIPROXY.getHost(), DEGRADATION_TOXIPROXY.getControlPort());
            return client.createProxy(
                    RATE_LIMIT_REDIS_PROXY_NAME,
                    "0.0.0.0:" + RATE_LIMIT_PROXY_LISTEN_PORT,
                    DEDICATED_AUTH_REDIS_ALIAS + ":" + REDIS_INTERNAL_PORT);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create the app→rate-limit-Redis Toxiproxy proxy", e);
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

    /**
     * Exposes the primary and replica as distinct qualified {@link JdbcTemplate} beans, each backed
     * by its own root-privileged connection, so the write-degradation test can drive {@link ReplicationControl} against
     * the same pair the app reads and writes through.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class HarnessDataSourceConfig {

        @Bean
        JdbcTemplate degradationPrimaryJdbcTemplate() {
            return new JdbcTemplate(adminDataSource(PRIMARY));
        }

        @Bean
        JdbcTemplate degradationReplicaJdbcTemplate() {
            return new JdbcTemplate(adminDataSource(REPLICA));
        }
    }
}
