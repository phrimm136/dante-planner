package org.danteplanner.backend.shared.ratelimit;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.lettuce.core.api.StatefulRedisConnection;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(MockitoExtension.class)
class RateLimitStoreStateTest {

    @Mock
    private StatefulRedisConnection<byte[], byte[]> heldRedis;

    @Mock
    private StatefulRedisConnection<byte[], byte[]> adoptedRedis;

    @Mock
    private ProxyManager<byte[]> proxyManager;

    private RateLimitStore.Connection held() {
        return new RateLimitStore.Connection(heldRedis, proxyManager);
    }

    private RateLimitStore.Connection adopted() {
        return new RateLimitStore.Connection(adoptedRedis, proxyManager);
    }

    @Test
    void closed_WhenConnected_HoldsTheConnection() {
        assertThat(new RateLimitStore.State.Connected(held()).closed())
                .isEqualTo(new RateLimitStore.State.Closed(List.of(held())));
    }

    @Test
    void closed_WhenConnecting_HoldsNothing() {
        assertThat(new RateLimitStore.State.Connecting(new CompletableFuture<>()).closed())
                .isEqualTo(new RateLimitStore.State.Closed(List.of()));
    }

    @Test
    void closed_WhenDisconnected_HoldsNothing() {
        assertThat(new RateLimitStore.State.Disconnected().closed())
                .isEqualTo(new RateLimitStore.State.Closed(List.of()));
    }

    @Test
    void closed_WhenAlreadyClosed_IsTheSameState() {
        RateLimitStore.State closed = new RateLimitStore.State.Closed(List.of(held()));

        assertThat(closed.closed()).isSameAs(closed);
    }

    @Test
    void adopting_WhenClosed_HoldsOnlyTheAdoptedConnection() {
        assertThat(new RateLimitStore.State.Closed(List.of(held())).adopting(adopted()))
                .isEqualTo(new RateLimitStore.State.Closed(List.of(adopted())));
    }

    @Test
    void adopting_WhenConnected_IsConnectedOnTheAdoptedConnection() {
        assertThat(new RateLimitStore.State.Connected(held()).adopting(adopted()))
                .isEqualTo(new RateLimitStore.State.Connected(adopted()));
    }

    @Test
    void adopting_WhenConnecting_IsConnectedOnTheAdoptedConnection() {
        assertThat(new RateLimitStore.State.Connecting(new CompletableFuture<>()).adopting(adopted()))
                .isEqualTo(new RateLimitStore.State.Connected(adopted()));
    }

    @Test
    void adopting_WhenDisconnected_IsConnectedOnTheAdoptedConnection() {
        assertThat(new RateLimitStore.State.Disconnected().adopting(adopted()))
                .isEqualTo(new RateLimitStore.State.Connected(adopted()));
    }
}
