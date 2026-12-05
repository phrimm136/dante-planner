package org.danteplanner.backend.shared.sse;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.context.support.GenericApplicationContext;

import org.junit.jupiter.api.Test;

import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.DefaultClientResources;

import org.danteplanner.backend.shared.redis.RedisRole;
import org.danteplanner.backend.shared.redis.RedisRoleHealth;
import org.danteplanner.backend.shared.redis.RedisRoleProbe;
import org.danteplanner.backend.shared.redis.RoomyProbeTimeouts;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.OwnThread;
import org.danteplanner.backend.support.PongRedis;
import org.danteplanner.backend.support.RedisEndpoints;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class SseSubscriptionTest {

    private final AtomicBoolean listening = new AtomicBoolean();
    private final AtomicInteger resubscribes = new AtomicInteger();
    private final AtomicInteger stopsListening = new AtomicInteger();
    private final List<Runnable> held = new ArrayList<>();
    private final Executor holding = held::add;

    @Test
    void connect_WhenListening_CompletesWithoutAnAttempt() {
        listening.set(true);
        SseSubscription subscription = subscription(resubscribes::incrementAndGet, holding);

        CompletableFuture<Void> connected = subscription.connect();

        assertThat(connected).isCompleted();
        assertThat(connected.isCompletedExceptionally()).isFalse();
        assertThat(resubscribes).hasValue(0);
        assertThat(held).isEmpty();
    }

    @Test
    void connect_WhenNotListening_StartsOneAttemptSharedByEveryCallUntilItEnds() {
        SseSubscription subscription = subscription(resubscribes::incrementAndGet, holding);

        CompletableFuture<Void> first = subscription.connect();
        CompletableFuture<Void> second = subscription.connect();
        CompletableFuture<Void> third = subscription.connect();

        assertThat(held).hasSize(1);
        assertThat(second).isSameAs(first);
        assertThat(third).isSameAs(first);
        assertThat(first).isNotDone();

        held.getFirst().run();

        assertThat(first).isCompleted();
        assertThat(first.isCompletedExceptionally()).isFalse();
        assertThat(resubscribes).hasValue(1);
    }

    @Test
    void connect_WhenTheLastAttemptFailed_StartsAnotherAttempt() {
        IllegalStateException refused = new IllegalStateException("refused");
        SseSubscription subscription = subscription(() -> {
            resubscribes.incrementAndGet();
            throw refused;
        }, holding);

        CompletableFuture<Void> failed = subscription.connect();
        held.getFirst().run();

        assertThat(failed.isCompletedExceptionally()).isTrue();
        assertThat(catchThrowable(failed::join)).isInstanceOf(CompletionException.class).cause().isSameAs(refused);

        CompletableFuture<Void> retried = subscription.connect();

        assertThat(held).hasSize(2);
        assertThat(retried).isNotSameAs(failed).isNotDone();
    }

    @Test
    void connect_WhenStopped_FailsAtOnceWithoutAnAttempt() {
        SseSubscription subscription = subscription(resubscribes::incrementAndGet, holding);

        subscription.stop();
        CompletableFuture<Void> notListening = subscription.connect();
        listening.set(true);
        CompletableFuture<Void> whileListening = subscription.connect();

        assertThat(notListening.isCompletedExceptionally()).isTrue();
        assertThat(whileListening.isCompletedExceptionally()).isTrue();
        assertThat(held).isEmpty();
        assertThat(resubscribes).hasValue(0);
    }

    @Test
    void connect_WhenTheExecutorRejectsTheAttempt_FailsWithTheRejectionAndTriesAgainNextTime() {
        RejectedExecutionException rejected = new RejectedExecutionException("shut down");
        AtomicInteger submissions = new AtomicInteger();
        SseSubscription subscription = subscription(resubscribes::incrementAndGet, task -> {
            submissions.incrementAndGet();
            throw rejected;
        });

        CompletableFuture<Void> first = subscription.connect();

        assertThat(first.isCompletedExceptionally()).isTrue();
        assertThat(catchThrowable(first::join)).isInstanceOf(CompletionException.class).cause().isSameAs(rejected);

        CompletableFuture<Void> second = subscription.connect();

        assertThat(second.isCompletedExceptionally()).isTrue();
        assertThat(submissions).hasValue(2);
        assertThat(resubscribes).hasValue(0);
    }

    @Test
    void stop_WhenAnAttemptWasQueuedBeforeIt_StopsListeningAndTheAttemptDoesNotResubscribe() {
        SseSubscription subscription = subscription(resubscribes::incrementAndGet, holding);
        CompletableFuture<Void> queued = subscription.connect();

        subscription.stop();
        held.getFirst().run();

        assertThat(stopsListening).hasValue(1);
        assertThat(resubscribes).hasValue(0);
        assertThat(queued.isCompletedExceptionally()).isTrue();
        assertThat(subscription.isRunning()).isFalse();
    }

    @Test
    void stop_WhenAnAttemptIsResubscribing_StopsListeningOnlyAfterTheAttemptEnds() {
        List<String> steps = new CopyOnWriteArrayList<>();
        CountDownLatch resubscribing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        SseSubscription subscription = new SseSubscription(listening::get, () -> {
            steps.add("resubscribe began");
            resubscribing.countDown();
            Hang.await(release, "the test releasing the resubscribe");
            steps.add("resubscribe ended");
        }, () -> steps.add("stopped listening"), OwnThread::start);
        CompletableFuture<Void> attempt = subscription.connect();
        Hang.await(resubscribing, "the attempt resubscribing");

        Thread stopping = Thread.ofPlatform().daemon().name("stopping").start(subscription::stop);
        Hang.until(() -> stopping.getState() == Thread.State.WAITING || steps.contains("stopped listening"),
                "the stop either waiting for the attempt or stopping the listener");
        release.countDown();
        Hang.ended(stopping, "the stop");

        assertThat(steps).containsExactly("resubscribe began", "resubscribe ended", "stopped listening");
        assertThat(attempt).isCompleted();
    }

    @Test
    void close_WhenTheBeanIsDestroyedWithoutALifecycleStop_StopsListeningOnceAndRefusesAttempts() {
        SseSubscription subscription = subscription(resubscribes::incrementAndGet, holding);

        subscription.close();
        subscription.close();

        assertThat(stopsListening).hasValue(1);
        assertThat(subscription.connect().isCompletedExceptionally()).isTrue();
        assertThat(held).isEmpty();
    }

    @Test
    void start_WhenStopped_RefusesInsteadOfLeavingFanOutDead() {
        SseSubscription subscription = subscription(resubscribes::incrementAndGet, holding);
        subscription.stop();

        assertThat(catchThrowable(subscription::start)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void contextPauseAndRestart_WhenTheSubscriptionIsABean_LeavesItListeningAndAbleToResubscribe() {
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.registerBean(SseSubscription.class,
                    () -> subscription(resubscribes::incrementAndGet, holding));
            context.refresh();
            SseSubscription subscription = context.getBean(SseSubscription.class);

            context.pause();
            context.restart();
            CompletableFuture<Void> attempt = subscription.connect();
            held.getFirst().run();

            assertThat(stopsListening).hasValue(0);
            assertThat(subscription.isRunning()).isTrue();
            assertThat(attempt.isCompletedExceptionally()).isFalse();
            assertThat(resubscribes).hasValue(1);
        }
        assertThat(stopsListening).hasValue(1);
    }

    @Test
    void role_WhenAsked_IsSseLocal() {
        assertThat(subscription(resubscribes::incrementAndGet, holding).role()).isEqualTo(RedisRole.SSE_LOCAL);
    }

    @Test
    void probe_WhenTheSubscriptionCannotBeMadeAndThenCan_OpensSseLocalAloneAndClosesIt() throws IOException {
        AtomicBoolean refusing = new AtomicBoolean(true);
        SseSubscription subscription = subscription(() -> {
            if (refusing.get()) {
                throw new IllegalStateException("refused");
            }
            listening.set(true);
        }, Runnable::run);
        RedisRoleHealth health = new RedisRoleHealth();
        ClientResources clientResources = DefaultClientResources.create();

        try (PongRedis redis = new PongRedis();
                RedisRoleProbe probe = new RedisRoleProbe(clientResources,
                        RedisEndpoints.everyRoleAt(redis.host(), redis.port()), health, List.of(subscription),
                        RoomyProbeTimeouts.BOTH_PHASES)) {
            probe.probeAtStartup();

            assertThat(EnumSet.allOf(RedisRole.class)).filteredOn(role -> !health.isAvailable(role))
                    .containsExactly(RedisRole.SSE_LOCAL);

            refusing.set(false);
            Hang.until(() -> {
                probe.probe();
                return health.isAvailable(RedisRole.SSE_LOCAL);
            }, "the probe closing sse-local once the subscription can be made");
        } finally {
            var _ = clientResources.shutdown();
        }

        assertThat(listening).isTrue();
    }

    private SseSubscription subscription(Runnable resubscribe, Executor attempts) {
        return new SseSubscription(listening::get, resubscribe, stopsListening::incrementAndGet, attempts);
    }
}
