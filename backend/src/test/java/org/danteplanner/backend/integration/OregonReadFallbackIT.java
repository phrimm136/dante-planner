package org.danteplanner.backend.integration;

import tools.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import com.zaxxer.hikari.HikariDataSource;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.util.UUID;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.planner.dto.UpsertPlannerRequest;
import org.danteplanner.backend.shared.config.ReadSourceHealthProbe;
import org.danteplanner.backend.shared.config.ReadSourceProperties;
import org.danteplanner.backend.shared.config.ReadSourceSelector;
import org.danteplanner.backend.shared.config.ReadSourcesConfig;
import org.danteplanner.backend.shared.freshness.FreshnessReadGuard;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.ProbeRounds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.support.UpsertRequests;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Tag("containerized")
@Import({TestConfig.class, CausalHarnessSupport.HarnessDataSourceConfig.class})
@ResourceLock(CausalHarnessSupport.SHARED_HARNESS)
class OregonReadFallbackIT {

    private static final String REPLICATED_TITLE = "oregon-fallback-replicated";
    private static final String PRIMARY_ONLY_TITLE = "oregon-fallback-primary-only";

    private static final int BREAKER_WINDOW = 2;

    private static final int READS_AFTER_THE_REOPENING = 4;

    private static final String BREAKER_STATE_GAUGE = "resilience4j.circuitbreaker.state";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private ReadSourceSelector readSourceSelector;

    @Autowired
    private ReadSourceHealthProbe readSourceHealthProbe;

    private CircuitBreaker primaryReadBreaker;

    @Autowired
    @Qualifier("primaryPool")
    private HikariDataSource primaryPool;

    @Autowired
    @Qualifier("primaryJdbcTemplate")
    private JdbcTemplate primaryJdbcTemplate;

    @Autowired
    @Qualifier("replicaJdbcTemplate")
    private JdbcTemplate replicaJdbcTemplate;

    private ReplicationControl replicationControl;

    @DynamicPropertySource
    static void oregonProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> JdbcUrls.withSessionStateTracking(primaryUrlThroughProxy()));
        registry.add("spring.datasource.username", CausalHarnessSupport.PRIMARY::getUsername);
        registry.add("spring.datasource.password", CausalHarnessSupport.PRIMARY::getPassword);
        registry.add("spring.flyway.url", CausalHarnessSupport.PRIMARY::getJdbcUrl);
        registry.add("spring.flyway.user", CausalHarnessSupport.PRIMARY::getUsername);
        registry.add("spring.flyway.password", CausalHarnessSupport.PRIMARY::getPassword);
        registry.add("redis.auth.host", CausalHarnessSupport.AUTH_REDIS::getRedisHost);
        registry.add("redis.auth.port", CausalHarnessSupport.AUTH_REDIS::getRedisPort);
        registry.add("redis.auth-local.host", CausalHarnessSupport.AUTH_REDIS::getRedisHost);
        registry.add("redis.auth-local.port", CausalHarnessSupport.AUTH_REDIS::getRedisPort);
        registry.add("redis.rate-limit.host", CausalHarnessSupport.RATE_LIMIT_REDIS::getRedisHost);
        registry.add("redis.rate-limit.port", CausalHarnessSupport.RATE_LIMIT_REDIS::getRedisPort);

        registry.add("datasource.routing.enabled", () -> "true");
        registry.add("datasource.read-sources[0].name", () -> ReadSourceProperties.PRIMARY);
        registry.add("datasource.read-sources[1].name", () -> OregonContext.REPLICA_SOURCE);
        registry.add("datasource.read-sources[1].url", CausalHarnessSupport.REPLICA::getJdbcUrl);
        registry.add("datasource.read-source-breaker.sliding-window-size", () -> BREAKER_WINDOW);
        registry.add("datasource.read-source-breaker.minimum-number-of-calls", () -> BREAKER_WINDOW);
    }

    private static String primaryUrlThroughProxy() {
        String listen = CausalHarnessSupport.APP_TO_PRIMARY_PROXY.getListen();
        int listenPort = Integer.parseInt(listen.substring(listen.lastIndexOf(':') + 1));
        return "jdbc:mysql://" + CausalHarnessSupport.TOXIPROXY.getHost() + ":"
                + CausalHarnessSupport.TOXIPROXY.getMappedPort(listenPort) + "/"
                + CausalHarnessSupport.PRIMARY.getDatabaseName();
    }

    @BeforeEach
    void restoreThePrimaryPath() throws IOException {
        CausalHarnessSupport.APP_TO_PRIMARY_PROXY.enable();
        new ToxiproxyControl(CausalHarnessSupport.APP_TO_PRIMARY_PROXY).removeWan();
        new ToxiproxyControl(CausalHarnessSupport.APP_TO_PRIMARY_PROXY).removeReplicationLatency();
        new ToxiproxyControl(CausalHarnessSupport.APP_TO_PRIMARY_PROXY).restoreOregonPrimary();
        replicationControl = new ReplicationControl(primaryJdbcTemplate, replicaJdbcTemplate);
        replicaJdbcTemplate.execute("START REPLICA");
        primaryReadBreaker = readSourceSelector.sources().getFirst().breaker();
        primaryReadBreaker.reset();
        assertThat(primaryPool.getJdbcUrl())
                .as("the Oregon primary must be reached through the proxy the test cuts")
                .isEqualTo(JdbcUrls.withSessionStateTracking(primaryUrlThroughProxy()));
    }

    @Test
    void read_WhenTheAuthorityReadsFirstOnAClosedBreaker_ServesTheWriteWithoutAMarkerWait() throws Exception {
        Session session = newSession("oregon-authority-");
        UUID plannerId = UUID.randomUUID();
        long waitsBefore = markerWaits();

        try {
            writePrimaryOnlyTitle(session, plannerId);

            assertThat(readTitle(session, plannerId)).isEqualTo(PRIMARY_ONLY_TITLE);
            assertThat(markerWaits())
                    .as("a read the closed-breaker authority serves first waits for no replica")
                    .isEqualTo(waitsBefore);
        } finally {
            replicationControl.startReplica();
            replicationControl.awaitCaughtUp();
        }
    }

    @Test
    void primaryReadBreaker_WhenPrimaryUnreachableWithoutTraffic_ProbeOpensTheBreaker() throws Exception {
        double openedBefore = transitions("closed", "open");

        try {
            cutThePrimary();
            awaitBreaker(CircuitBreaker.State.OPEN);

            assertThat(transitions("closed", "open")).isGreaterThanOrEqualTo(openedBefore + 1);
            assertThat(breakerStateGauge("open")).isEqualTo(1.0);
        } finally {
            restoreThePrimary();
        }
    }

    @Test
    void primaryReadBreaker_WhenPrimaryReturnsWithoutTraffic_ProbeClosesTheBreaker() throws Exception {
        Session session = newSession("oregon-probe-close-");
        UUID plannerId = UUID.randomUUID();

        try {
            writePrimaryOnlyTitle(session, plannerId);
            cutThePrimary();
            awaitBreaker(CircuitBreaker.State.OPEN);

            CausalHarnessSupport.APP_TO_PRIMARY_PROXY.enable();
            awaitBreaker(CircuitBreaker.State.CLOSED);

            assertThat(readTitle(session, plannerId))
                    .as("a closed breaker sends reads back to the primary")
                    .isEqualTo(PRIMARY_ONLY_TITLE);
        } finally {
            restoreThePrimary();
            replicationControl.startReplica();
            replicationControl.awaitCaughtUp();
        }
    }

    @Test
    void primaryReadBreaker_WhenOpen_ServesUnchangedReadsFromTheReplicaAndFailsWritesTyped() throws Exception {
        Session session = newSession("oregon-breaker-");
        UUID plannerId = UUID.randomUUID();

        try {
            upsert(session, plannerId, REPLICATED_TITLE, false).andExpect(status().is2xxSuccessful());
            replicationControl.awaitCaughtUp();
            assertThat(readTitle(session, plannerId))
                    .as("closed breaker: reads go to the primary")
                    .isEqualTo(REPLICATED_TITLE);

            cutThePrimary();
            awaitBreaker(CircuitBreaker.State.OPEN);

            assertThat(readTitle(session, plannerId))
                    .as("open breaker: a planner unchanged since before the cut is served by the Seoul replica")
                    .isEqualTo(REPLICATED_TITLE);
            upsert(session, UUID.randomUUID(), "oregon-breaker-blocked-write", false)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("WRITE_TEMPORARILY_UNAVAILABLE"));
        } finally {
            restoreThePrimary();
            replicationControl.startReplica();
            replicationControl.awaitCaughtUp();
        }
    }

    @Test
    void primaryReadBreaker_WhenPrimaryFailsAgainRightAfterRecovery_ReadsStayUp() throws Exception {
        Session session = newSession("oregon-relapse-");
        UUID plannerId = UUID.randomUUID();

        try {
            upsert(session, plannerId, REPLICATED_TITLE, false).andExpect(status().is2xxSuccessful());
            replicationControl.awaitCaughtUp();
            cutThePrimary();
            awaitBreaker(CircuitBreaker.State.OPEN);
            CausalHarnessSupport.APP_TO_PRIMARY_PROXY.enable();
            awaitBreaker(CircuitBreaker.State.CLOSED);

            cutThePrimary();
            ProbeRounds.run(readSourceHealthProbe, ReadSourceProperties.PROBE_FAILURE_THRESHOLD - 1);
            assertThat(primaryReadBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
            ProbeRounds.run(readSourceHealthProbe, 1);
            assertThat(primaryReadBreaker.getState())
                    .as("the probe round reaching the failure threshold reopens the breaker")
                    .isEqualTo(CircuitBreaker.State.OPEN);
            for (int read = 0; read < READS_AFTER_THE_REOPENING; read++) {
                ProbeRounds.run(readSourceHealthProbe, 1);
                readStaysUp(session, plannerId);
            }
        } finally {
            restoreThePrimary();
        }
    }

    private void readStaysUp(Session session, UUID plannerId) throws Exception {
        mockMvc.perform(get("/api/planner/md/" + plannerId).cookie(session.auth(), session.device()))
                .andExpect(status().isOk());
    }

    private void writePrimaryOnlyTitle(Session session, UUID plannerId) throws Exception {
        upsert(session, plannerId, REPLICATED_TITLE, false).andExpect(status().is2xxSuccessful());
        replicationControl.awaitCaughtUp();
        replicationControl.stopReplica();
        upsert(session, plannerId, PRIMARY_ONLY_TITLE, true).andExpect(status().is2xxSuccessful());
    }

    private void cutThePrimary() throws IOException {
        CausalHarnessSupport.APP_TO_PRIMARY_PROXY.disable();
        primaryPool.getHikariPoolMXBean().softEvictConnections();
    }

    private void restoreThePrimary() throws IOException {
        CausalHarnessSupport.APP_TO_PRIMARY_PROXY.enable();
        awaitBreaker(CircuitBreaker.State.CLOSED);
    }

    private void awaitBreaker(CircuitBreaker.State expected) {
        ProbeRounds.until(readSourceHealthProbe, () -> primaryReadBreaker.getState() == expected,
                "the probe moving the breaker to " + expected);
    }

    private String readTitle(Session session, UUID plannerId) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/planner/md/" + plannerId)
                        .cookie(session.auth(), session.device()))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.title");
    }

    private ResultActions upsert(Session session, UUID plannerId, String title, boolean overwrite)
            throws Exception {
        UpsertPlannerRequest request = UpsertRequests.draft().id(plannerId.toString()).title(title).build();
        String path = "/api/planner/md/" + plannerId + (overwrite ? "?force=true" : "");
        return mockMvc.perform(put(path).with(withAllowedOrigin())
                .cookie(session.auth(), session.device())
                .contentType(APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)));
    }

    private Session newSession(String emailPrefix) {
        User user = TestDataFactory.createTestUser(
                userRepository, emailPrefix + UUID.randomUUID() + "@example.com");
        return new Session(
                AuthCookies.accessToken(TestDataFactory.generateAccessToken(jwtTokenService, user)),
                AuthCookies.freshDeviceId());
    }

    private long markerWaits() {
        return meterRegistry.find(FreshnessReadGuard.READ_WAIT).timers().stream().mapToLong(Timer::count).sum();
    }

    private double transitions(String from, String to) {
        Counter counter = meterRegistry.find(ReadSourcesConfig.BREAKER_TRANSITIONS)
                .tag("source", ReadSourceProperties.PRIMARY).tag("from", from).tag("to", to).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private double breakerStateGauge(String state) {
        Gauge gauge = meterRegistry.find(BREAKER_STATE_GAUGE)
                .tag("name", ReadSourcesConfig.breakerName(ReadSourceProperties.PRIMARY)).tag("state", state).gauge();
        return gauge == null ? Double.NaN : gauge.value();
    }

    private record Session(Cookie auth, Cookie device) {
    }
}
