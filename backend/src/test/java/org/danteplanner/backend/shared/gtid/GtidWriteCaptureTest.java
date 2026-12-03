package org.danteplanner.backend.shared.gtid;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.stream.Stream;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.gtid.GtidWriteCapture.CaptureOutcome;

class GtidWriteCaptureTest {

    private static final String UUID_A = "3e11fa47-71ca-11e1-9e33-c80aa9429562";

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final GtidWriteCapture capture = new GtidWriteCapture(meterRegistry);

    @BeforeEach
    void openWindow() {
        capture.begin();
    }

    @AfterEach
    void tearDown() {
        capture.clear();
    }

    @Test
    void ownGtidUnionAcrossCommits_WhenTwoCommits_UnionsGtids() {
        capture.recordCommit(UUID_A + ":100");
        capture.recordCommit(UUID_A + ":101");

        assertThat(capture.pollCapturedGtid()).isEqualTo(new Option.Some<>(UUID_A + ":100-101"));
    }

    @Test
    void ownGtidUnionAcrossCommits_WhenNoWindowOpen_RecordsNothing() {
        capture.clear();
        capture.recordCommit(UUID_A + ":100");

        assertThat(capture.pollCapturedGtid())
                .as("a commit on a thread serving no request must leave no state behind")
                .isEqualTo(new Option.None<>());
    }

    @Test
    void redisOnlyWrite_WhenNoTxCommitted_ReturnsEmpty() {
        assertThat(capture.pollCapturedGtid()).isEqualTo(new Option.None<>());
    }

    @Test
    void recordCommit_WhenNoWindowIsOpen_RecordsAndCountsNothing() {
        capture.clear();

        capture.recordCommit(UUID_A + ":100");

        assertThat(capture.pollCapturedGtid()).isEqualTo(new Option.None<>());
        assertThat(meterRegistry.counter("gtid.capture").count()).isEqualTo(0.0);
    }

    @Test
    void takeCapture_WhenTwoCommitsShareAWindow_TakesTheirUnionOnce() {
        capture.recordCommit(UUID_A + ":100");
        capture.recordCommit(UUID_A + ":101");

        assertThat(capture.takeCapture()).isEqualTo(new CaptureOutcome.Taken(UUID_A + ":100-101"));
        assertThat(capture.takeCapture()).isEqualTo(new CaptureOutcome.NothingCaptured());
        assertThat(meterRegistry.counter("gtid.capture").count()).isEqualTo(2.0);
    }

    static Stream<Arguments> taggedSets() {
        String u = UUID_A;
        return Stream.of(
                Arguments.of(Set.of(u + ":tag:1-3"), u + ":tag:1-3"),
                Arguments.of(Set.of(u + ":tag:1-3", u + ":tag:4", u + ":1-2"), u + ":1-2," + u + ":tag:1-4"),
                Arguments.of(Set.of(u + ":TAG:5"), u + ":tag:5-5"),
                Arguments.of(Set.of(u + ":1-3:tag:5:7-8"), u + ":1-3," + u + ":tag:5-5:7-8"),
                Arguments.of(Set.of(u + ":100", u + ":101"), u + ":100-101"));
    }

    @ParameterizedTest
    @MethodSource("taggedSets")
    void unionGtidSets_WhenTheSetsCarryTags_UnionsEachTagApart(Set<String> gtidSets, String union) {
        assertThat(GtidWriteCapture.unionGtidSets(gtidSets)).isEqualTo(union);
    }
}
