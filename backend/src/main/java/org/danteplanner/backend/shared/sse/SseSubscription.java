package org.danteplanner.backend.shared.sse;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

import org.springframework.context.SmartLifecycle;

import org.danteplanner.backend.shared.MutableState;
import org.danteplanner.backend.shared.redis.RedisRole;
import org.danteplanner.backend.shared.redis.RoleConnector;

public final class SseSubscription implements RoleConnector, SmartLifecycle, AutoCloseable {

    private static final CompletableFuture<Void> LISTENING = CompletableFuture.completedFuture(null);

    private final BooleanSupplier listening;
    private final Runnable resubscribe;
    private final Runnable stopListening;
    private final Executor attempts;
    private final ReentrantLock attemptLock = new ReentrantLock();
    private final ReentrantLock listenerLock = new ReentrantLock();
    @MutableState
    private volatile State state = new State.Idle();

    public SseSubscription(BooleanSupplier listening, Runnable resubscribe, Runnable stopListening,
            Executor attempts) {
        this.listening = listening;
        this.resubscribe = resubscribe;
        this.stopListening = stopListening;
        this.attempts = attempts;
    }

    @Override
    public RedisRole role() {
        return RedisRole.SSE_LOCAL;
    }

    @Override
    public CompletableFuture<Void> connect() {
        attemptLock.lock();
        try {
            return switch (state) {
                case State.Stopped stopped -> CompletableFuture.failedFuture(
                        new IllegalStateException("SSE subscription stopped"));
                case State.Attempting attempting when listening.getAsBoolean() -> LISTENING;
                case State.Attempting attempting when !attempting.attempt().isDone() -> attempting.attempt();
                case State.Attempting attempting -> startAttempt();
                case State.Idle idle -> listening.getAsBoolean() ? LISTENING : startAttempt();
            };
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(e);
        } finally {
            attemptLock.unlock();
        }
    }

    @Override
    public void start() {
        throw new IllegalStateException("A stopped SSE subscription does not start again");
    }

    @Override
    public void close() {
        stop();
    }

    @Override
    public void stop() {
        State previous;
        attemptLock.lock();
        try {
            previous = state;
            state = new State.Stopped();
        } finally {
            attemptLock.unlock();
        }
        if (previous instanceof State.Stopped) {
            return;
        }
        listenerLock.lock();
        try {
            stopListening.run();
        } finally {
            listenerLock.unlock();
        }
    }

    @Override
    public boolean isRunning() {
        return !(state instanceof State.Stopped);
    }

    @Override
    public boolean isAutoStartup() {
        return false;
    }

    @Override
    public boolean isPauseable() {
        return false;
    }

    private CompletableFuture<Void> startAttempt() {
        CompletableFuture<Void> attempt = CompletableFuture.runAsync(this::resubscribeUnlessStopped, attempts);
        state = new State.Attempting(attempt);
        return attempt;
    }

    private void resubscribeUnlessStopped() {
        listenerLock.lock();
        try {
            if (!isRunning()) {
                throw new IllegalStateException("SSE subscription stopped");
            }
            resubscribe.run();
        } finally {
            listenerLock.unlock();
        }
    }

    private sealed interface State {

        record Idle() implements State {
        }

        record Attempting(CompletableFuture<Void> attempt) implements State {
        }

        record Stopped() implements State {
        }
    }
}
