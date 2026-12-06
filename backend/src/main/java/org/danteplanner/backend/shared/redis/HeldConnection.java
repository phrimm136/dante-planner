package org.danteplanner.backend.shared.redis;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import io.lettuce.core.RedisException;
import io.lettuce.core.api.StatefulRedisConnection;
import java.util.List;

import org.danteplanner.backend.shared.MutableState;

final class HeldConnection {

    private static final CompletableFuture<Void> NOTHING_TO_CLOSE = CompletableFuture.completedFuture(null);

    private final Supplier<CompletableFuture<StatefulRedisConnection<String, String>>> connector;
    @MutableState
    private State state = new State.Disconnected();

    HeldConnection(Supplier<CompletableFuture<StatefulRedisConnection<String, String>>> connector) {
        this.connector = connector;
    }

    synchronized CompletableFuture<String> ping() {
        return switch (state) {
            case State.Closed closed -> CompletableFuture.failedFuture(new RedisException("Redis role probe closed"));
            case State.Live live when isUsable(live.attempt()) -> pingOn(live.attempt());
            case State.Held held -> pingOn(reconnect());
            case State.Disconnected disconnected -> pingOn(reconnect());
        };
    }

    private CompletableFuture<String> pingOn(CompletableFuture<StatefulRedisConnection<String, String>> pinged) {
        return pinged.thenCompose(connection -> connection.async().ping().toCompletableFuture())
                .whenComplete((pong, failure) -> {
                    if (failure != null) {
                        pingFailedOn(pinged);
                    }
                });
    }

    private CompletableFuture<StatefulRedisConnection<String, String>> reconnect() {
        var _ = discard();
        CompletableFuture<StatefulRedisConnection<String, String>> attempt = connector.get();
        state = new State.Live(attempt);
        return attempt;
    }

    private synchronized void pingFailedOn(CompletableFuture<StatefulRedisConnection<String, String>> pinged) {
        state = state.afterPingFailure(pinged);
    }

    synchronized CompletableFuture<Void> discardUnlessConnecting() {
        return switch (state) {
            case State.Held held when held.attempt().isDone() -> discard();
            case State.Held held -> NOTHING_TO_CLOSE;
            case State.Disconnected disconnected -> NOTHING_TO_CLOSE;
            case State.Closed closed -> {
                state = closed.withoutSettled();
                yield NOTHING_TO_CLOSE;
            }
        };
    }

    synchronized CompletableFuture<Void> close() {
        CompletableFuture<Void> closing = discardUnlessConnecting();
        state = state.closed();
        return closing;
    }

    private CompletableFuture<Void> discard() {
        return switch (state) {
            case State.Held held -> {
                state = new State.Disconnected();
                yield held.attempt().thenCompose(StatefulRedisConnection::closeAsync);
            }
            case State.Disconnected disconnected -> NOTHING_TO_CLOSE;
            case State.Closed closed -> NOTHING_TO_CLOSE;
        };
    }

    private static boolean isUsable(CompletableFuture<StatefulRedisConnection<String, String>> attempt) {
        return switch (attempt.state()) {
            case RUNNING -> true;
            case SUCCESS -> attempt.resultNow().isOpen();
            case FAILED, CANCELLED -> false;
        };
    }

    sealed interface State {

        State afterPingFailure(CompletableFuture<StatefulRedisConnection<String, String>> pinged);

        State closed();

        record Disconnected() implements State {

            @Override
            public State afterPingFailure(CompletableFuture<StatefulRedisConnection<String, String>> pinged) {
                return this;
            }

            @Override
            public State closed() {
                return new Closed(List.of());
            }
        }

        sealed interface Held extends State {

            CompletableFuture<StatefulRedisConnection<String, String>> attempt();

            // Lettuce fails a dropped connection's in-flight command before isOpen() turns false.
            @SuppressWarnings("ReferenceEquality")
            @Override
            default State afterPingFailure(CompletableFuture<StatefulRedisConnection<String, String>> pinged) {
                return attempt() == pinged ? new PingFailed(pinged) : this;
            }

            @Override
            default State closed() {
                return new Closed(List.of(attempt()));
            }
        }

        record Live(CompletableFuture<StatefulRedisConnection<String, String>> attempt) implements Held {
        }

        record PingFailed(CompletableFuture<StatefulRedisConnection<String, String>> attempt) implements Held {
        }

        record Closed(List<CompletableFuture<StatefulRedisConnection<String, String>>> inFlight) implements State {

            public Closed {
                inFlight = List.copyOf(inFlight);
            }

            @Override
            public State afterPingFailure(CompletableFuture<StatefulRedisConnection<String, String>> pinged) {
                return this;
            }

            @Override
            public State closed() {
                return this;
            }

            Closed withoutSettled() {
                inFlight.stream().filter(CompletableFuture::isDone).forEach(attempt -> {
                    var _ = attempt.thenCompose(StatefulRedisConnection::closeAsync);
                });
                return new Closed(inFlight.stream().filter(attempt -> !attempt.isDone()).toList());
            }
        }
    }
}
