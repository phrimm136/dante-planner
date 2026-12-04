package org.danteplanner.backend.shared;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ActiveProfiles;

import org.springframework.boot.test.context.SpringBootTest;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.MeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class StartupGaugesTest {

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void refusedSubjectsGauge_WhenTheContextStarts_IsRegistered() {
        assertThat(meterRegistry.find("rate_limit.refused_subjects").gauge()).isNotNull();
    }

    @Test
    void connectionsGauge_WhenTheContextStarts_IsRegisteredForEachStreamKind() {
        assertThat(meterRegistry.find("sse.connections").gauges())
                .extracting(gauge -> gauge.getId().getTag("stream"))
                .containsExactlyInAnyOrder("user", "comment");
    }
}
