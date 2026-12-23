package org.danteplanner.backend.integration;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import tools.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.pool.HikariPool;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.planner.dto.UpsertPlannerRequest;
import org.danteplanner.backend.shared.config.ReadSourceProperties;
import org.danteplanner.backend.shared.config.ReadSourceSelector;
import org.danteplanner.backend.shared.config.ReadSourcesConfig;
import org.danteplanner.backend.shared.exception.DegradationErrorConstants;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.freshness.FreshnessReadGuard;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.ProbeRounds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.support.UpsertRequests;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;
import static org.hamcrest.Matchers.is;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class TwoRegionHarnessIT extends ReplicaRoutingHarnessSupport {

    private static final String REPLICATED_TITLE = "two-region-replicated";
    private static final String PRIMARY_ONLY_TITLE = "two-region-primary-only";
    private static final int OK = 200;
    private static final String READ_UNAVAILABLE_ANSWER = "503 READ_TEMPORARILY_UNAVAILABLE";


    private static final String BREAKER_STATE_GAUGE = "resilience4j.circuitbreaker.state";
    private static final String POOL_ACQUIRE_TIMER = "hikaricp.connections.acquire";
    private static final String ALIVE_BYPASS_WINDOW_FIELD = "aliveBypassWindowMs";

    private static OregonContext oregon;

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
    private DataSource dataSource;

    @Autowired
    private ReadSourceSelector readSourceSelector;

    @AfterAll
    static void closeOregon() {
        if (oregon != null) {
            oregon.close();
        }
    }

    @Test
    void oregonWrite_WhenAuthorReadsInSeoul_ReturnsTheWrittenSyncVersionAfterOneMarkerWait() throws Exception {
        Session session = newSession("two-region-ryw-");
        UUID plannerId = UUID.randomUUID();

        try {
            MvcResult written = writePrimaryOnlyTitle(session, plannerId);
            long writtenVersion = syncVersion(written);
            long waitsBefore = seoulMarkerTimeouts();

            mockMvc.perform(get(plannerPath(plannerId))
                            .cookie(session.auth(), session.device()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.title", is(PRIMARY_ONLY_TITLE)))
                    .andExpect(jsonPath("$.syncVersion").value(writtenVersion));
            assertThat(seoulMarkerTimeouts())
                    .as("the Seoul read must leave its stopped replica after one marker wait")
                    .isEqualTo(waitsBefore + 1);
        } finally {
            replicationControl.startReplica();
            replicationControl.awaitCaughtUp();
        }
    }

    @Test
    void oregonRead_WhenThePrimaryRouteDropsAndReturnsWhileTheBreakerIsClosed_AnswersReadUnavailable()
            throws Exception {
        Session session = newSession("two-region-dead-read-");
        UUID plannerId = UUID.randomUUID();
        MockMvc oregonMvc = oregon().mockMvc();
        upsert(oregonMvc, session, plannerId, REPLICATED_TITLE, false).andExpect(status().isCreated());

        afterAPrimaryDropHikariLendsUnvalidated(() -> oregonMvc
                .perform(get(plannerPath(plannerId)).cookie(session.auth(), session.device()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(DegradationErrorConstants.READ_UNAVAILABLE.code())));
    }

    @Test
    void oregonWrite_WhenThePrimaryRouteDropsAndReturnsWhileTheBreakerIsClosed_AnswersWriteUnavailable()
            throws Exception {
        Session session = newSession("two-region-dead-write-");
        UUID plannerId = UUID.randomUUID();
        MockMvc oregonMvc = oregon().mockMvc();
        upsert(oregonMvc, session, plannerId, REPLICATED_TITLE, false).andExpect(status().isCreated());

        afterAPrimaryDropHikariLendsUnvalidated(() -> upsert(oregonMvc, session, plannerId, PRIMARY_ONLY_TITLE, true)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(DegradationErrorConstants.DB_UNAVAILABLE.code())));
    }

    @Test
    void oregonPrimaryCut_WhenBothRegionsWrite_OnlyOregonAnswersWriteUnavailable() throws Exception {
        Session session = newSession("two-region-cut-write-");
        MockMvc oregonMvc = oregon().mockMvc();

        try {
            cutOregonPrimary();
            awaitOregonBreaker(CircuitBreaker.State.OPEN);

            upsert(oregonMvc, session, UUID.randomUUID(), "two-region-oregon-blocked", false)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("WRITE_TEMPORARILY_UNAVAILABLE"));
            upsert(mockMvc, session, UUID.randomUUID(), "two-region-seoul-write", false)
                    .andExpect(status().isCreated());
        } finally {
            restoreOregonPrimary();
        }
    }

    @Test
    void oregonOwnerRead_WhenPrimaryCut_IsServedThroughTheFallbackReplicaPool() throws Exception {
        Session session = newSession("two-region-cut-read-");
        UUID plannerId = UUID.randomUUID();
        upsert(oregon().mockMvc(), session, plannerId, REPLICATED_TITLE, false).andExpect(status().isCreated());
        replicationControl.awaitCaughtUp();

        try {
            cutOregonPrimary();
            awaitOregonBreaker(CircuitBreaker.State.OPEN);
            long acquisitionsBefore = fallbackAcquisitions();

            oregon().mockMvc().perform(get(plannerPath(plannerId)).cookie(session.auth(), session.device()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.title", is(REPLICATED_TITLE)));

            assertThat(fallbackAcquisitions())
                    .as("the read must acquire a connection from the Oregon %s pool",
                            OregonContext.REPLICA_SOURCE)
                    .isGreaterThanOrEqualTo(acquisitionsBefore + 1);
        } finally {
            restoreOregonPrimary();
        }
    }

    @Test
    void oregonPrimaryRestore_WhenProbeSucceeds_OregonReadsThePrimaryAgain() throws Exception {
        Session session = newSession("two-region-restore-");
        UUID plannerId = UUID.randomUUID();

        try {
            upsert(oregon().mockMvc(), session, plannerId, REPLICATED_TITLE, false).andExpect(status().isCreated());
            replicationControl.awaitCaughtUp();
            cutOregonPrimary();
            awaitOregonBreaker(CircuitBreaker.State.OPEN);
            assertThat(oregonTitle(session, plannerId))
                    .as("an open breaker serves a planner unchanged since before the cut from the replica")
                    .isEqualTo(REPLICATED_TITLE);

            replicationControl.stopReplica();
            upsert(mockMvc, session, plannerId, PRIMARY_ONLY_TITLE, true).andExpect(status().isOk());

            toxiproxyControl.restoreOregonPrimary();
            List<String> answers = new ArrayList<>();
            ProbeRounds.until(oregon().probe(), () -> {
                answers.add(uncheckedOregonAnswer(session, plannerId));
                return !answers.getLast().equals(READ_UNAVAILABLE_ANSWER);
            }, "the probe closing the breaker after the restore so reads reach the primary");
            assertThat(answers.getLast())
                    .as("the first Oregon answer after the restore that is not 503, after %s", answers)
                    .isEqualTo(OK + " " + PRIMARY_ONLY_TITLE);
        } finally {
            restoreOregonPrimary();
            replicationControl.startReplica();
            replicationControl.awaitCaughtUp();
        }
    }

    @Test
    void readSkips_WhenSeoulSkippedItsReplicaOnThisThread_AreAbsentAfterTheRequest() throws Exception {
        ReadSourceSelector.Source replica = readSourceSelector.sources().getFirst();
        ReadSourceSelector.skip(replica);
        try {
            assertThat(readSourceSelector.current())
                    .as("the probe must see a skip when one is set")
                    .isEqualTo(new Option.Some<>(readSourceSelector.sources().getLast()));
        } finally {
            ReadSourceSelector.clearSkips();
        }
        Session session = newSession("two-region-skips-");
        UUID plannerId = UUID.randomUUID();

        try {
            writePrimaryOnlyTitle(session, plannerId);
            long waitsBefore = seoulMarkerTimeouts();
            mockMvc.perform(get(plannerPath(plannerId)).cookie(session.auth(), session.device()))
                    .andExpect(status().isOk());
            assertThat(seoulMarkerTimeouts()).as("the Seoul read skipped its replica").isEqualTo(waitsBefore + 1);

            assertThat(readSourceSelector.current())
                    .as("no skip survives the Seoul request")
                    .isEqualTo(new Option.Some<>(replica));
            oregon().mockMvc().perform(get(plannerPath(plannerId)).cookie(session.auth(), session.device()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.title", is(PRIMARY_ONLY_TITLE)));
        } finally {
            replicationControl.startReplica();
            replicationControl.awaitCaughtUp();
        }
    }

    @Test
    void seoulPrimaryBreaker_WhenOpen_LeavesTheOregonPrimaryBreakerClosed() {
        double oregonOpenedBefore = oregonTransitions("closed", "open");
        CircuitBreaker seoulPrimary = readSourceSelector.sources().getLast().breaker();

        try {
            seoulPrimary.transitionToOpenState();

            assertThat(oregonBreakerGauge("closed"))
                    .as("the Oregon breaker for the primary stays closed while Seoul's is open")
                    .isEqualTo(1.0);
            assertThat(oregonTransitions("closed", "open"))
                    .as("opening Seoul's breaker records no transition in Oregon")
                    .isEqualTo(oregonOpenedBefore);
            assertThat(seoulPrimary.getState())
                    .as("Seoul's breaker was open throughout the Oregon checks")
                    .isEqualTo(CircuitBreaker.State.OPEN);
        } finally {
            seoulPrimary.reset();
        }
    }

    private double oregonTransitions(String from, String to) {
        Counter counter = oregon().meterRegistry().find(ReadSourcesConfig.BREAKER_TRANSITIONS)
                .tag("source", ReadSourceProperties.PRIMARY).tag("from", from).tag("to", to).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private static OregonContext oregon() {
        if (oregon == null) {
            oregon = OregonContext.start();
        }
        return oregon;
    }

    private MvcResult writePrimaryOnlyTitle(Session session, UUID plannerId) throws Exception {
        upsert(oregon().mockMvc(), session, plannerId, REPLICATED_TITLE, false).andExpect(status().isCreated());
        replicationControl.awaitCaughtUp();
        replicationControl.stopReplica();
        return upsert(oregon().mockMvc(), session, plannerId, PRIMARY_ONLY_TITLE, true)
                .andExpect(status().isOk())
                .andReturn();
    }

    private void afterAPrimaryDropHikariLendsUnvalidated(Request request) throws Exception {
        HikariPool pool = (HikariPool) oregonPrimaryPool().getHikariPoolMXBean();
        Field aliveBypassWindow = HikariPool.class.getDeclaredField(ALIVE_BYPASS_WINDOW_FIELD);
        aliveBypassWindow.setAccessible(true);
        long configuredWindow = aliveBypassWindow.getLong(pool);
        aliveBypassWindow.setLong(pool, Long.MAX_VALUE);
        try {
            toxiproxyControl.cutOregonPrimary();
            toxiproxyControl.restoreOregonPrimary();

            request.send();

            assertThat(oregonBreakerGauge("closed")).isEqualTo(1.0);
        } finally {
            aliveBypassWindow.setLong(pool, configuredWindow);
            pool.softEvictConnections();
        }
    }

    private void cutOregonPrimary() throws IOException {
        toxiproxyControl.cutOregonPrimary();
        // Disabling the proxy kills every pooled socket, and Hikari lends an entry used in the last 500 ms unvalidated.
        oregonPrimaryPool().getHikariPoolMXBean().softEvictConnections();
    }

    private void restoreOregonPrimary() throws IOException {
        toxiproxyControl.restoreOregonPrimary();
        awaitOregonBreaker(CircuitBreaker.State.CLOSED);
        HikariDataSource primaryPool = oregonPrimaryPool();
        Hang.until(() -> lendsAConnection(primaryPool), "the Oregon primary pool lending a connection after the restore");
    }

    private static HikariDataSource oregonPrimaryPool() {
        return oregon().mockMvc().getDispatcherServlet().getWebApplicationContext()
                .getBean("primaryPool", HikariDataSource.class);
    }

    private void awaitOregonBreaker(CircuitBreaker.State expected) {
        String state = expected.name().toLowerCase(Locale.ROOT);
        ProbeRounds.until(oregon().probe(), () -> oregonBreakerGauge(state) == 1.0,
                "the Oregon probe moving the breaker to " + expected);
    }

    private double oregonBreakerGauge(String state) {
        Gauge gauge = oregon().meterRegistry().find(BREAKER_STATE_GAUGE)
                .tag("name", ReadSourcesConfig.breakerName(ReadSourceProperties.PRIMARY)).tag("state", state).gauge();
        return gauge == null ? Double.NaN : gauge.value();
    }

    private long fallbackAcquisitions() {
        Timer timer = oregon().meterRegistry().find(POOL_ACQUIRE_TIMER)
                .tag("pool", OregonContext.REPLICA_SOURCE).timer();
        assertThat(timer).as("the Oregon context meters the %s pool", OregonContext.REPLICA_SOURCE)
                .isNotNull();
        return timer.count();
    }

    private long seoulMarkerTimeouts() {
        Timer timer = meterRegistry.find(FreshnessReadGuard.READ_WAIT)
                .tag(FreshnessReadGuard.SOURCE_TAG, readSourceSelector.sources().getFirst().name())
                .tag(FreshnessReadGuard.OUTCOME_TAG, FreshnessReadGuard.TIMEOUT).timer();
        return timer == null ? 0 : timer.count();
    }

    private String uncheckedOregonAnswer(Session session, UUID plannerId) {
        try {
            MvcResult result = oregon().mockMvc().perform(get(plannerPath(plannerId))
                            .cookie(session.auth(), session.device()))
                    .andReturn();
            int answered = result.getResponse().getStatus();
            String body = result.getResponse().getContentAsString();
            return answered + " " + JsonPath.read(body, answered == OK ? "$.title" : "$.code");
        } catch (Exception e) {
            throw new IllegalStateException("the Oregon read failed", e);
        }
    }

    private String oregonTitle(Session session, UUID plannerId) throws Exception {
        MvcResult result = oregon().mockMvc().perform(get(plannerPath(plannerId))
                        .cookie(session.auth(), session.device()))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.title");
    }

    private ResultActions upsert(MockMvc target, Session session, UUID plannerId, String title, boolean overwrite)
            throws Exception {
        UpsertPlannerRequest request = UpsertRequests.draft().id(plannerId.toString()).title(title).build();
        String path = plannerPath(plannerId) + (overwrite ? "?force=true" : "");
        return target.perform(put(path).with(withAllowedOrigin())
                .cookie(session.auth(), session.device())
                .contentType(APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)));
    }

    private static String plannerPath(UUID plannerId) {
        return "/api/planner/md/" + plannerId;
    }

    private static long syncVersion(MvcResult result) throws Exception {
        Number version = JsonPath.read(result.getResponse().getContentAsString(), "$.syncVersion");
        return version.longValue();
    }

    private Session newSession(String emailPrefix) {
        User user = TestDataFactory.createTestUser(
                userRepository, emailPrefix + UUID.randomUUID() + "@example.com");
        return new Session(
                AuthCookies.accessToken(TestDataFactory.generateAccessToken(jwtTokenService, user)),
                AuthCookies.freshDeviceId());
    }

    private record Session(Cookie auth, Cookie device) {
    }

    @FunctionalInterface
    private interface Request {
        void send() throws Exception;
    }
}
