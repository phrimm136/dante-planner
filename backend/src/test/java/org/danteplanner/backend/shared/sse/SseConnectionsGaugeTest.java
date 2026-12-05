package org.danteplanner.backend.shared.sse;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;

import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.danteplanner.backend.comment.service.PlannerCommentSseService;
import org.danteplanner.backend.planner.api.PlannerAccess;
import org.danteplanner.backend.planner.api.PlannerThread;
import org.danteplanner.backend.shared.freshness.ScopedRead;
import org.danteplanner.backend.shared.security.Viewer;
import org.danteplanner.backend.support.FakeStreamSessions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.shared.dto.NotificationSetting.ON;

class SseConnectionsGaugeTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Clock CLOCK = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    private static final StreamSessionProvider.PresentedTokens NO_TOKEN =
            new StreamSessionProvider.PresentedTokens.NoToken();

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final SseService userStreams = new SseService(MAPPER,
            userId -> new NotificationPreferenceProvider.Preferences(ON, ON, ON), userId -> "ab12c",
            new FakeStreamSessions(), new SyncTaskExecutor(), new UniformStreamSpread(), CLOCK);
    private final PlannerCommentSseService commentStreams = new PlannerCommentSseService(MAPPER,
            new PublishedPlanners(), new SyncTaskExecutor(), new UniformStreamSpread(), CLOCK);

    @BeforeEach
    void setUp() {
        userStreams.bindTo(registry);
        commentStreams.bindTo(registry);
    }

    @Test
    void connectionsGauge_WhenNoStreamIsOpen_ReadsZeroForEachKind() {
        assertThat(connections("user")).isZero();
        assertThat(connections("comment")).isZero();
    }

    @Test
    void connectionsGauge_WhenTwoUserStreamsAndOneCommentStreamAreOpen_ReadsEachKindsCount() throws Exception {
        userStreams.subscribe(1L, UUID.randomUUID(), NO_TOKEN);
        userStreams.subscribe(2L, UUID.randomUUID(), NO_TOKEN);
        commentStreams.subscribe(UUID.randomUUID(), UUID.randomUUID(), new Viewer.Guest());

        assertThat(connections("user")).isEqualTo(2.0);
        assertThat(connections("comment")).isEqualTo(1.0);
    }

    @Test
    void connectionsGauge_WhenOneOfTwoUserStreamsEnds_ReadsOne() throws Exception {
        SseEmitter ending = userStreams.subscribe(1L, UUID.randomUUID(), NO_TOKEN);
        userStreams.subscribe(2L, UUID.randomUUID(), NO_TOKEN);

        ending.complete();
        userStreams.cleanupZombieConnections();

        assertThat(connections("user")).isEqualTo(1.0);
    }

    private double connections(String stream) {
        return registry.get(AbstractSseService.CONNECTIONS_GAUGE)
                .tag(AbstractSseService.STREAM_TAG, stream)
                .gauge()
                .value();
    }

    private static final class PublishedPlanners implements PlannerAccess {

        @Override
        public PlannerThread requireExisting(UUID plannerId) {
            throw new UnsupportedOperationException("the comment stream's subscribe checks publication only");
        }

        @Override
        public ScopedRead<UUID> checkPublished(UUID plannerId) {
            return new ScopedRead<>(plannerId, Set.of());
        }
    }
}
