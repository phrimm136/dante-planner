package org.danteplanner.backend.shared.entity;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;

import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.comment.service.PlannerCommentSseService;
import org.danteplanner.backend.planner.api.PlannerAccess;
import org.danteplanner.backend.planner.api.PlannerThread;
import org.danteplanner.backend.shared.sse.StreamSessionProvider;
import org.danteplanner.backend.shared.freshness.ScopedRead;
import org.danteplanner.backend.shared.security.Viewer;
import org.danteplanner.backend.shared.sse.NotificationPreferenceProvider;
import org.danteplanner.backend.shared.sse.SseService;
import org.danteplanner.backend.shared.sse.UniformStreamSpread;
import org.danteplanner.backend.support.FakeStreamSessions;
import org.danteplanner.backend.support.SseStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.shared.dto.NotificationSetting.ON;

class SseConnectedPayloadParityTest {

    private static final Path CONNECTED = Path.of("../testdata/sse-connected.json");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SUFFIX = "ab12c";
    private static final Clock CLOCK = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    @Test
    void connectedFile_WhenComparedWithEachStreamsFirstFrame_HoldsBothPayloads() throws Exception {
        JsonNode connected = MAPPER.readTree(Files.readString(CONNECTED, StandardCharsets.UTF_8));

        assertThat(firstData(userStream().subscribe(1L, UUID.randomUUID(), new StreamSessionProvider.PresentedTokens.NoToken())))
                .isEqualTo(connected.get("user"));
        assertThat(firstData(commentStream().subscribe(UUID.randomUUID(), UUID.randomUUID(), new Viewer.Guest())))
                .isEqualTo(connected.get("comment"));
        assertThat(connected.propertyNames()).containsExactlyInAnyOrder("user", "comment");
    }

    private static SseService userStream() {
        return new SseService(MAPPER, userId -> new NotificationPreferenceProvider.Preferences(ON, ON, ON),
                userId -> SUFFIX, new FakeStreamSessions(), new SyncTaskExecutor(), new UniformStreamSpread(), CLOCK);
    }

    private static PlannerCommentSseService commentStream() {
        return new PlannerCommentSseService(MAPPER, new PublishedPlanners(), new SyncTaskExecutor(),
                new UniformStreamSpread(), CLOCK);
    }

    private static JsonNode firstData(SseEmitter emitter) throws Exception {
        SseStream.Frame first = SseStream.framesOf(emitter).getFirst();
        assertThat(first.event()).isEqualTo("connected");
        return MAPPER.readTree(first.data());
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
