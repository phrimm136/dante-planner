package org.danteplanner.backend.shared.entity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.sse.SseConstants;

import static org.assertj.core.api.Assertions.assertThat;

class SseHeartbeatIntervalParityTest {

    private static final Path HEARTBEATS = Path.of("../testdata/sse-heartbeat.json");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void heartbeatFile_WhenComparedWithSseConstants_HoldsEveryStreamInterval() throws IOException {
        JsonNode heartbeats = MAPPER.readTree(Files.readString(HEARTBEATS, StandardCharsets.UTF_8));

        assertThat(heartbeats.get("user").asLong())
                .isEqualTo(SseConstants.USER_STREAM_HEARTBEAT_INTERVAL_MS);
        assertThat(heartbeats.get("comment").asLong())
                .isEqualTo(SseConstants.COMMENT_STREAM_HEARTBEAT_INTERVAL_MS);
        assertThat(heartbeats.propertyNames()).containsExactlyInAnyOrder("user", "comment");
    }
}
