package org.danteplanner.backend.shared.redis;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import io.lettuce.core.api.StatefulRedisConnection;

import static org.assertj.core.api.Assertions.assertThat;

class HeldConnectionStateTest {

    private final CompletableFuture<StatefulRedisConnection<String, String>> pinged = new CompletableFuture<>();
    private final CompletableFuture<StatefulRedisConnection<String, String>> other = new CompletableFuture<>();

    @Test
    void afterPingFailure_WhenLiveOnThePingedAttempt_IsPingFailedOnIt() {
        assertThat(new HeldConnection.State.Live(pinged).afterPingFailure(pinged))
                .isEqualTo(new HeldConnection.State.PingFailed(pinged));
    }

    @Test
    void afterPingFailure_WhenPingFailedOnThePingedAttempt_IsPingFailedOnIt() {
        assertThat(new HeldConnection.State.PingFailed(pinged).afterPingFailure(pinged))
                .isEqualTo(new HeldConnection.State.PingFailed(pinged));
    }

    @Test
    void afterPingFailure_WhenLiveOnAnotherAttempt_IsTheSameState() {
        HeldConnection.State live = new HeldConnection.State.Live(other);

        assertThat(live.afterPingFailure(pinged)).isSameAs(live);
    }

    @Test
    void afterPingFailure_WhenPingFailedOnAnotherAttempt_IsTheSameState() {
        HeldConnection.State failed = new HeldConnection.State.PingFailed(other);

        assertThat(failed.afterPingFailure(pinged)).isSameAs(failed);
    }

    @Test
    void afterPingFailure_WhenDisconnected_IsTheSameState() {
        HeldConnection.State disconnected = new HeldConnection.State.Disconnected();

        assertThat(disconnected.afterPingFailure(pinged)).isSameAs(disconnected);
    }

    @Test
    void afterPingFailure_WhenClosed_IsTheSameState() {
        HeldConnection.State closed = new HeldConnection.State.Closed(List.of(pinged));

        assertThat(closed.afterPingFailure(pinged)).isSameAs(closed);
    }

    @Test
    void closed_WhenLive_HoldsItsAttempt() {
        assertThat(new HeldConnection.State.Live(pinged).closed())
                .isEqualTo(new HeldConnection.State.Closed(List.of(pinged)));
    }

    @Test
    void closed_WhenPingFailed_HoldsItsAttempt() {
        assertThat(new HeldConnection.State.PingFailed(pinged).closed())
                .isEqualTo(new HeldConnection.State.Closed(List.of(pinged)));
    }

    @Test
    void closed_WhenDisconnected_HoldsNothing() {
        assertThat(new HeldConnection.State.Disconnected().closed())
                .isEqualTo(new HeldConnection.State.Closed(List.of()));
    }

    @Test
    void closed_WhenAlreadyClosed_IsTheSameState() {
        HeldConnection.State closed = new HeldConnection.State.Closed(List.of(pinged));

        assertThat(closed.closed()).isSameAs(closed);
    }
}
