package org.danteplanner.backend.shared.freshness;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import ch.qos.logback.classic.Level;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.danteplanner.backend.shared.config.BoundedRedisConnections;
import org.danteplanner.backend.shared.config.ReadSourceProperties;
import org.danteplanner.backend.shared.config.ReadSourceSelector;
import org.danteplanner.backend.shared.failure.OnUndeclared;
import org.danteplanner.backend.shared.redis.RedisRole;
import org.danteplanner.backend.shared.redis.RedisRoleHealth;
import org.danteplanner.backend.shared.redis.RedisRoleProbe;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LogCapture;
import org.danteplanner.backend.support.RealClockBounds;
import org.danteplanner.backend.support.RedisEndpoints;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MarkerStoreTest {

    private static final String REFUSED_HOST = "127.0.0.1";
    private static final int REFUSED_PORT = 1;
    private static final String SERVER_A = "3e11fa47-71ca-11e1-9e33-c80aa9429562";
    private static final String SERVER_B = "8f9e0d1c-2b3a-4c5d-6e7f-8a9b0c1d2e3f";
    private static final MarkerStore.Settings SETTINGS =
            new MarkerStore.Settings(1, Duration.ofSeconds(1), Duration.ofHours(1), OnUndeclared.COUNT);
    private static final MarkerStore.Settings IMPATIENT_SETTINGS =
            new MarkerStore.Settings(1, Duration.ofMillis(1), Duration.ofHours(1), OnUndeclared.COUNT);
    private static final MarkerStore.Settings ROOMY_SETTINGS =
            new MarkerStore.Settings(1, RealClockBounds.ROOMY_WAIT_BOUND, Duration.ofHours(1), OnUndeclared.COUNT);

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private LettuceConnectionFactory refused;
    private List<MarkerStore.Source> sources;
    private MarkerStore store;

    @BeforeEach
    void setUp() {
        refused = BoundedRedisConnections.connectionFactory(new RedisStandaloneConfiguration(REFUSED_HOST, REFUSED_PORT));
        refused.afterPropertiesSet();
        StringRedisTemplate template = new StringRedisTemplate(refused);
        template.afterPropertiesSet();
        sources = List.of(new MarkerStore.Source(RedisRole.AUTH_LOCAL, template),
                new MarkerStore.Source(RedisRole.AUTH, template));
        store = new MarkerStore(refused, refused.getRequiredNativeClient().getResources(), sources,
                new RedisRoleHealth(), SETTINGS, meters);
    }

    @AfterEach
    void tearDown() {
        store.close();
        refused.destroy();
    }

    @Test
    void highestSequences_WhenAUuidHasSeveralIntervals_KeepsItsHighestEnd() {
        assertThat(MarkerStore.highestSequences(SERVER_A + ":1-5:7-9:12," + SERVER_B + ":3"))
                .containsExactly(Map.entry(SERVER_A, 12L), Map.entry(SERVER_B, 3L));
    }

    @Test
    void highestSequences_WhenTheUuidIsUpperCase_KeysItLowerCase() {
        assertThat(MarkerStore.highestSequences(SERVER_A.toUpperCase(Locale.ROOT) + ":1-5"))
                .containsExactly(Map.entry(SERVER_A, 5L));
    }

    static Stream<Arguments> taggedSets() {
        String upper = SERVER_A.toUpperCase(Locale.ROOT);
        return Stream.of(
                Arguments.of(upper + ":1-5:tag:1-3:7", Map.of(SERVER_A, 5L, SERVER_A + ":tag", 7L)),
                Arguments.of(upper + ":TAG:4", Map.of(SERVER_A + ":tag", 4L)),
                Arguments.of(upper + ":1-5:7-9:12", Map.of(SERVER_A, 12L)));
    }

    @ParameterizedTest
    @MethodSource("taggedSets")
    void highestSequences_WhenTheSetCarriesTags_KeepsEachTagsHighestSequenceApart(
            String gtidSet, Map<String, Long> highest) {
        assertThat(MarkerStore.highestSequences(gtidSet)).isEqualTo(highest);
    }

    @Test
    void viewOf_WhenAFieldIsTagged_ReadsBackAsATaggedSet() {
        assertThat(MarkerStore.viewOf(Map.of(SERVER_A + ":tag", "7", SERVER_A, "5")))
                .isEqualTo(new MarkerStore.MarkerView.At(SERVER_A + ":1-5," + SERVER_A + ":tag:1-7"));
    }

    @Test
    void raiseArguments_WhenGivenATtlAndASet_LeadsWithTheTtlInMillisThenUuidSequencePairs() {
        assertThat(MarkerStore.raiseArguments(Duration.ofHours(1), SERVER_B + ":1-4," + SERVER_A + ":1-9"))
                .containsExactly("3600000", SERVER_A, "9", SERVER_B, "4");
    }

    @Test
    void viewOf_WhenTheHashIsEmpty_IsAbsent() {
        assertThat(MarkerStore.viewOf(Map.of())).isEqualTo(new MarkerStore.MarkerView.Absent());
    }

    @Test
    void viewOf_WhenTheHashHoldsSeveralServers_IsTheirGtidSetFromOneInUuidOrder() {
        assertThat(MarkerStore.viewOf(Map.of(SERVER_B, "4", SERVER_A, "9")))
                .isEqualTo(new MarkerStore.MarkerView.At(SERVER_A + ":1-9," + SERVER_B + ":1-4"));
    }

    @Test
    void readOrder_WhenTheRegionReadsAReplicaFirst_ReadsTheLocalStoreThenTheAuthStore() {
        MarkerStore.Source local = new MarkerStore.Source(RedisRole.AUTH_LOCAL, null);
        MarkerStore.Source auth = new MarkerStore.Source(RedisRole.AUTH, null);

        assertThat(ReadSourceProperties.ReadOrder.REPLICA_FIRST.stores(local, auth)).containsExactly(local, auth);
    }

    @Test
    void readOrder_WhenTheRegionReadsThePrimaryFirst_ReadsOnlyTheAuthStore() {
        MarkerStore.Source local = new MarkerStore.Source(RedisRole.AUTH_LOCAL, null);
        MarkerStore.Source auth = new MarkerStore.Source(RedisRole.AUTH, null);

        assertThat(ReadSourceProperties.ReadOrder.PRIMARY_FIRST.stores(local, auth)).containsExactly(auth);
    }

    @Test
    void raise_WhenTheWriteStoreIsDown_CountsAFailureWithoutThrowing() {
        store.raise(new FreshnessDeclaration.Scopes(Set.of(new FreshnessScope.Global())), SERVER_A + ":1-3");

        Hang.until(() -> meters.counter(MarkerStore.RAISE_FAILURES).count() == 1.0,
                "the marker-raise worker counting the failed raise");
        assertThat(meters.counter(MarkerStore.RAISE_FAILURES).count()).isEqualTo(1.0);
        assertThat(meters.counter(MarkerStore.WAIT_TIMEOUTS).count()).isZero();
    }

    @Test
    void raise_WhenTheWriteStoreAcceptsTheConnectAndNeverAnswers_CountsOneAbandonedRaise() throws IOException {
        try (ServerSocket silent = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            LettuceConnectionFactory unanswered = BoundedRedisConnections.connectionFactory(
                    new RedisStandaloneConfiguration(silent.getInetAddress().getHostAddress(), silent.getLocalPort()));
            unanswered.afterPropertiesSet();
            try (MarkerStore slow = new MarkerStore(unanswered, unanswered.getRequiredNativeClient().getResources(),
                    List.of(), new RedisRoleHealth(), IMPATIENT_SETTINGS, meters)) {
                slow.raise(new FreshnessDeclaration.Scopes(Set.of(new FreshnessScope.Global())), SERVER_A + ":1-3");

                assertThat(meters.get("freshness.marker.raise.abandoned").counter().count()).isEqualTo(1.0);
            } finally {
                unanswered.destroy();
            }
        }
        assertThat(meters.get("freshness.marker.raise.abandoned").counter().count()).isEqualTo(1.0);
        assertThat(meters.counter(MarkerStore.RAISE_FAILURES).count()).isLessThanOrEqualTo(1.0);
        assertThat(meters.counter(MarkerStore.WAIT_TIMEOUTS).count()).isZero();
    }

    @Test
    void raise_WhenTheStoreIsClosed_CountsAFailureWithoutWaitingForTheBound() {
        MarkerStore roomy =
                new MarkerStore(refused, refused.getRequiredNativeClient().getResources(), sources,
                        new RedisRoleHealth(), ROOMY_SETTINGS, meters);
        roomy.close();

        long start = System.nanoTime();
        roomy.raise(new FreshnessDeclaration.Scopes(Set.of(new FreshnessScope.Global())), SERVER_A + ":1-3");
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(elapsed).isLessThan(ROOMY_SETTINGS.waitBound().dividedBy(2));
        assertThat(meters.counter(MarkerStore.RAISE_FAILURES).count()).isEqualTo(1.0);
    }

    @Test
    void read_WhenEverySourceErrors_IsUnknownForEveryScope() {
        FreshnessScope entity = new FreshnessScope.Planner(UUID.randomUUID());
        FreshnessScope catalog = new FreshnessScope.Global();

        assertThat(store.read(new MarkerStore.MarkerQuery.Read(Set.of(entity, catalog)))).containsOnly(
                Map.entry(entity, new MarkerStore.MarkerView.Unknown()),
                Map.entry(catalog, new MarkerStore.MarkerView.Unknown()));
    }

    @Test
    void read_WhenEverySourcesRoleIsUnavailable_IsUnknownWithoutTryingAStore() {
        RedisRoleHealth unavailable = new RedisRoleHealth();
        FreshnessScope scope = new FreshnessScope.Planner(UUID.randomUUID());
        try (RedisRoleProbe probe = new RedisRoleProbe(refused.getRequiredNativeClient().getResources(),
                RedisEndpoints.everyRoleAt(REFUSED_HOST, REFUSED_PORT), unavailable, List.of(),
                RedisRoleProbe.Timeouts.PRODUCTION);
                MarkerStore skipping = new MarkerStore(refused, refused.getRequiredNativeClient().getResources(),
                        sources, unavailable, SETTINGS, meters);
                LogCapture capture = LogCapture.onThisThread(MarkerStore.class)) {
            probe.probeAtStartup();

            assertThat(skipping.read(new MarkerStore.MarkerQuery.Read(Set.of(scope))))
                    .containsExactly(Map.entry(scope, new MarkerStore.MarkerView.Unknown()));
            assertThat(capture.at(Level.WARN)).as("no store was tried, so none failed").isEmpty();
        }
    }

    @Test
    void markerQuery_WhenTheSourceIsThePrimary_IsNoneWhateverTheScopes() {
        assertThat(MarkerStore.MarkerQuery.of(ReadSourceSelector.Authority.PRIMARY, List.of(new FreshnessScope.Global())))
                .isEqualTo(new MarkerStore.MarkerQuery.None());
    }

    @Test
    void markerQuery_WhenAReplicaHasNoScopes_IsNone() {
        assertThat(MarkerStore.MarkerQuery.of(ReadSourceSelector.Authority.REPLICA, List.of()))
                .isEqualTo(new MarkerStore.MarkerQuery.None());
    }

    @Test
    void markerQuery_WhenAReplicaHasScopes_ReadsExactlyThoseScopes() {
        FreshnessScope entity = new FreshnessScope.Planner(UUID.randomUUID());
        FreshnessScope catalog = new FreshnessScope.Global();

        assertThat(MarkerStore.MarkerQuery.of(ReadSourceSelector.Authority.REPLICA, List.of(entity, catalog)))
                .isEqualTo(new MarkerStore.MarkerQuery.Read(Set.of(entity, catalog)));
    }

    @Test
    void markerQueryRead_WhenGivenNoScope_IsRejected() {
        assertThatThrownBy(() -> new MarkerStore.MarkerQuery.Read(Set.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a marker read names at least one scope");
    }

    @Test
    void settings_WhenTheWaitBoundReachesTheCommandTimeout_AreInvalid() {
        assertThat(new MarkerStore.Settings(1, BoundedRedisConnections.COMMAND_TIMEOUT, Duration.ofHours(1), OnUndeclared.COUNT)
                .isWaitBoundUnderTheCommandTimeout()).isFalse();
        assertThat(SETTINGS.isWaitBoundUnderTheCommandTimeout()).isTrue();
    }
}
