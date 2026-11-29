package org.danteplanner.backend.support;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A one-shot switch of the fake belongs to the connections that exist when it is armed. A test
 * arms one for the connection it holds and then opens a replacement; the replacement's handshake
 * sends a PING of its own, and whichever handler thread runs first must not decide which
 * connection the switch lands on.
 */
class PongRedisTest {

    private static final String PING = "*1\r\n$4\r\nPING\r\n";

    @Test
    void delayNextPingReply_WhenAConnectionOpensAfterwards_AnswersItsPingAtOnce() throws Exception {
        try (PongRedis redis = new PongRedis();
                Socket established = connect(redis)) {
            assertThat(Hang.get(reply(established), "the established connection's first PING")).isEqualTo("+PONG");
            redis.delayNextPingReply();

            try (Socket later = connect(redis)) {
                assertThat(Hang.get(reply(later), "the PING of a connection opened after the switch"))
                        .isEqualTo("+PONG");

                CompletableFuture<String> delayed = reply(established);
                Hang.get(redis.delayedPingArrived(), "the established connection's PING reaching the switch");
                assertThat(delayed).as("the held reply").isNotDone();
                redis.releaseDelayedPingReply();
                assertThat(Hang.get(delayed, "the delayed PING once released")).isEqualTo("+PONG");
            }
        }
    }

    @Test
    void refuseNextPing_WhenAConnectionOpensAfterwards_AnswersItsPingWithPong() throws Exception {
        try (PongRedis redis = new PongRedis();
                Socket established = connect(redis)) {
            assertThat(Hang.get(reply(established), "the established connection's first PING")).isEqualTo("+PONG");
            redis.refuseNextPing();

            try (Socket later = connect(redis)) {
                assertThat(Hang.get(reply(later), "the PING of a connection opened after the switch"))
                        .isEqualTo("+PONG");
                assertThat(Hang.get(reply(established), "the refused PING")).isEqualTo("-ERR ping refused");
            }
        }
    }

    private static Socket connect(PongRedis redis) throws IOException {
        return new Socket(redis.host(), redis.port());
    }

    private static CompletableFuture<String> reply(Socket socket) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                socket.getOutputStream().write(PING.getBytes(StandardCharsets.UTF_8));
                socket.getOutputStream().flush();
                return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
                        .readLine();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
