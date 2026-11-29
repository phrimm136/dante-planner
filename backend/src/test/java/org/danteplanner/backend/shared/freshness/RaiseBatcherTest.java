package org.danteplanner.backend.shared.freshness;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;

import org.danteplanner.backend.shared.config.BoundedRedisConnections;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LogCapture;
import org.danteplanner.backend.support.RealClockBounds;

import static org.assertj.core.api.Assertions.assertThat;

class RaiseBatcherTest {

    private static final Duration WAIT_BOUND = Duration.ofSeconds(1);
    private static final Duration ROOMY_BOUND = RealClockBounds.ROOMY_WAIT_BOUND.plus(MarkerStore.RAISE_MARGIN);
    private static final String[] KEYS = {new FreshnessScope.Global().key()};
    private static final String[] ARGUMENTS = {"3600000", "3e11fa47-71ca-11e1-9e33-c80aa9429562", "7"};
    private static final String WAIT = "WAIT";
    private static final String UNBOUNDED_WAIT = "0";

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final Counter raiseFailures = meters.counter(MarkerStore.RAISE_FAILURES);
    private final Counter waitTimeouts = meters.counter(MarkerStore.WAIT_TIMEOUTS);
    private final Counter raiseAbandoned = meters.counter(MarkerStore.RAISE_ABANDONED);

    @Test
    void raise_WhenABatchThrowsAnUncheckedException_FailsThatBatchAndRaisesTheNextOnTheSameWorker()
            throws IOException {
        List<Thread> workers = new CopyOnWriteArrayList<>();
        AtomicInteger endpoints = new AtomicInteger();
        try (FakeRedis redis = new FakeRedis(WaitReply.ACKNOWLEDGES, false);
                RaiseBatcher batcher = new RaiseBatcher(() -> {
                    workers.add(Thread.currentThread());
                    if (endpoints.getAndIncrement() == 0) {
                        throw new IllegalStateException("injected");
                    }
                    return redis.endpoint();
                }, 1, RealClockBounds.ROOMY_WAIT_BOUND, MarkerStore.RAISE_MARGIN, raiseFailures,
                        waitTimeouts, raiseAbandoned, System::nanoTime)) {
            long start = System.nanoTime();
            RaiseBatcher.RaiseOutcome first = batcher.raise(KEYS, ARGUMENTS);
            Duration firstElapsed = Duration.ofNanos(System.nanoTime() - start);
            double failuresAfterFirst = raiseFailures.count();

            RaiseBatcher.RaiseOutcome second = batcher.raise(KEYS, ARGUMENTS);

            assertThat(first).isEqualTo(RaiseBatcher.RaiseOutcome.FAILED);
            assertThat(firstElapsed).as("released by the failed batch, not by the bound").isLessThan(RealClockBounds.ROOMY_WAIT_BOUND.dividedBy(2));
            assertThat(failuresAfterFirst).isEqualTo(1.0);
            assertThat(second).isEqualTo(RaiseBatcher.RaiseOutcome.RAISED);
            assertThat(raiseFailures.count()).isEqualTo(1.0);
            assertThat(raiseAbandoned.count()).as("a raise that failed or was acknowledged in time").isZero();
            assertThat(workers).hasSize(2).containsOnly(workers.get(0));
        }
    }

    @Test
    void raise_WhenTheWorkerDied_LogsTheDeathAndStartsANewWorkerThatRaises() throws Exception {
        List<Thread> workers = new CopyOnWriteArrayList<>();
        try (LogCapture logs = LogCapture.onThread(RaiseBatcher.THREAD_NAME, RaiseBatcher.class);
                FakeRedis redis = new FakeRedis(WaitReply.ACKNOWLEDGES, false);
                RaiseBatcher batcher = new RaiseBatcher(() -> {
                    workers.add(Thread.currentThread());
                    if (workers.size() == 1) {
                        throw new StackOverflowError("injected");
                    }
                    return redis.endpoint();
                }, 1, RealClockBounds.ROOMY_WAIT_BOUND, MarkerStore.RAISE_MARGIN, raiseFailures,
                        waitTimeouts, raiseAbandoned, System::nanoTime)) {
            RaiseBatcher.RaiseOutcome first = batcher.raise(KEYS, ARGUMENTS);
            double failuresAfterFirst = raiseFailures.count();
            Hang.until(() -> !workers.get(0).isAlive(), "the first worker dying");

            RaiseBatcher.RaiseOutcome second = batcher.raise(KEYS, ARGUMENTS);

            assertThat(first).isEqualTo(RaiseBatcher.RaiseOutcome.FAILED);
            assertThat(failuresAfterFirst).isEqualTo(1.0);
            assertThat(logs.at(Level.ERROR)).extracting(ILoggingEvent::getFormattedMessage)
                    .anySatisfy(message -> assertThat(message).contains("died; the next raise starts a new one"));
            assertThat(second).isEqualTo(RaiseBatcher.RaiseOutcome.RAISED);
            assertThat(workers).hasSize(2).doesNotHaveDuplicates();
        }
    }

    @Test
    void raise_WhenTheBatcherIsClosed_ReturnsFalseAndStartsNoWorker() {
        AtomicInteger endpoints = new AtomicInteger();
        RaiseBatcher batcher = new RaiseBatcher(() -> {
            endpoints.incrementAndGet();
            throw new IllegalStateException("no endpoint after close");
        }, 1, WAIT_BOUND, MarkerStore.RAISE_MARGIN, raiseFailures, waitTimeouts, raiseAbandoned, System::nanoTime);
        batcher.close();
        ThreadGroup callers = new ThreadGroup("raise-after-close");
        AtomicReference<RaiseBatcher.RaiseOutcome> raised = new AtomicReference<>();
        Thread caller = new Thread(callers, () -> raised.set(batcher.raise(KEYS, ARGUMENTS)), "raise-caller");

        caller.start();
        Hang.ended(caller, "the raise after close returning");

        assertThat(raised.get()).isEqualTo(RaiseBatcher.RaiseOutcome.FAILED);
        assertThat(callers.activeCount()).as("threads started by the raise").isZero();
        assertThat(endpoints.get()).isZero();
        assertThat(raiseFailures.count()).isEqualTo(1.0);
    }

    @Test
    void raise_WhenTheDeadlinePassesBeforeTheWaitIsAwaited_CountsAWaitTimeoutAndReleasesTheBatchAtOnce()
            throws Exception {
        AtomicLong now = new AtomicLong();
        AtomicReference<Thread> worker = new AtomicReference<>();
        try (FakeRedis redis = new FakeRedis(WaitReply.NEVER, true);
                RaiseBatcher batcher = new RaiseBatcher(() -> {
                    worker.set(Thread.currentThread());
                    return redis.endpoint();
                }, 1, RealClockBounds.ROOMY_WAIT_BOUND, MarkerStore.RAISE_MARGIN, raiseFailures,
                        waitTimeouts, raiseAbandoned, now::get)) {
            CompletableFuture<RaiseBatcher.RaiseOutcome> raised = CompletableFuture.supplyAsync(() -> batcher.raise(KEYS, ARGUMENTS));
            Hang.await(redis.evalshaReceived, "the fake receiving EVALSHA");
            Hang.until(() -> worker.get().getState() == Thread.State.TIMED_WAITING, "the worker parking on the reply");

            now.set(ROOMY_BOUND.multipliedBy(2).toNanos());
            long released = System.nanoTime();
            redis.releaseEvalsha.countDown();
            RaiseBatcher.RaiseOutcome result = Hang.get(raised, "the held raise after release");
            Duration elapsed = Duration.ofNanos(System.nanoTime() - released);

            assertThat(result).isEqualTo(RaiseBatcher.RaiseOutcome.RAISED);
            assertThat(elapsed).isLessThan(RealClockBounds.ROOMY_WAIT_BOUND.dividedBy(2));
            assertThat(waitTimeouts.count()).isEqualTo(1.0);
            assertThat(raiseFailures.count()).isZero();
            assertThat(redis.commands)
                    .filteredOn(command -> command.get(0).equalsIgnoreCase(WAIT))
                    .noneMatch(command -> command.get(2).equals(UNBOUNDED_WAIT));
        }
    }

    @Test
    void raise_WhenConnectingSpentPartOfTheBound_SendsTheWaitWithTheTimeLeftAndCountsAWaitTimeout()
            throws Exception {
        Duration connectCost = Duration.ofMillis(700);
        AtomicLong now = new AtomicLong();
        try (FakeRedis redis = new FakeRedis(WaitReply.TIMES_OUT, false,
                () -> now.addAndGet(connectCost.toNanos()));
                RaiseBatcher batcher = new RaiseBatcher(redis::endpoint, 1, RealClockBounds.ROOMY_WAIT_BOUND, MarkerStore.RAISE_MARGIN,
                        raiseFailures, waitTimeouts, raiseAbandoned, now::get)) {
            RaiseBatcher.RaiseOutcome raised = batcher.raise(KEYS, ARGUMENTS);

            assertThat(redis.waitTimeouts())
                    .singleElement()
                    .satisfies(timeout -> assertThat(timeout).isBetween(1L,
                            ROOMY_BOUND.minus(connectCost).minus(MarkerStore.RAISE_MARGIN).toMillis()));
            assertThat(raised).isEqualTo(RaiseBatcher.RaiseOutcome.RAISED);
            assertThat(waitTimeouts.count()).isEqualTo(1.0);
            assertThat(raiseFailures.count()).isZero();
        }
    }

    @Test
    void raise_WhenConnectingLeftNoMoreThanTheMargin_SendsNoWaitAndCountsAWaitTimeout() throws Exception {
        Duration connectCost = RealClockBounds.ROOMY_WAIT_BOUND.plusMillis(100);
        AtomicLong now = new AtomicLong();
        try (FakeRedis redis = new FakeRedis(WaitReply.TIMES_OUT, false,
                () -> now.addAndGet(connectCost.toNanos()));
                RaiseBatcher batcher = new RaiseBatcher(redis::endpoint, 1, RealClockBounds.ROOMY_WAIT_BOUND, MarkerStore.RAISE_MARGIN,
                        raiseFailures, waitTimeouts, raiseAbandoned, now::get)) {
            RaiseBatcher.RaiseOutcome raised = batcher.raise(KEYS, ARGUMENTS);

            assertThat(raised).isEqualTo(RaiseBatcher.RaiseOutcome.RAISED);
            assertThat(redis.waitTimeouts()).isEmpty();
            assertThat(waitTimeouts.count()).isEqualTo(1.0);
            assertThat(raiseFailures.count()).isZero();
        }
    }

    @Test
    void raise_WhenTheCallersBoundPassesBeforeItsBatchLands_CountsOneAbandonedRaiseWhoseMarkerStillLands()
            throws Exception {
        CountDownLatch connectable = new CountDownLatch(1);
        try (FakeRedis redis = new FakeRedis(WaitReply.ACKNOWLEDGES, false);
                RaiseBatcher batcher = new RaiseBatcher(() -> {
                    Hang.await(connectable, "the caller giving up before the worker connects");
                    return redis.endpoint();
                }, 1, WAIT_BOUND, MarkerStore.RAISE_MARGIN, raiseFailures, waitTimeouts, raiseAbandoned, () -> 0L)) {
            RaiseBatcher.RaiseOutcome abandoned = batcher.raise(KEYS, ARGUMENTS);
            double abandonedAtTheBound = raiseAbandoned.count();
            List<List<String>> sentAtTheBound = List.copyOf(redis.commands);
            connectable.countDown();
            Hang.until(() -> redis.commands.stream().anyMatch(command -> command.get(0).equalsIgnoreCase("EVALSHA")),
                    "the abandoned raise landing on the worker's first connection");

            RaiseBatcher.RaiseOutcome next = batcher.raise(KEYS, ARGUMENTS);

            assertThat(abandoned).isEqualTo(RaiseBatcher.RaiseOutcome.FAILED);
            assertThat(abandonedAtTheBound).isEqualTo(1.0);
            assertThat(sentAtTheBound).isEmpty();
            assertThat(next).isEqualTo(RaiseBatcher.RaiseOutcome.RAISED);
            assertThat(redis.commands)
                    .as("the abandoned raise and the one after it")
                    .filteredOn(command -> command.get(0).equalsIgnoreCase("EVALSHA"))
                    .hasSize(2);
            assertThat(raiseAbandoned.count()).isEqualTo(1.0);
            assertThat(raiseFailures.count()).isZero();
            assertThat(waitTimeouts.count()).isZero();
        }
    }

    @Test
    void raise_WhenTheCallersBoundPassesAndItsBatchThenFails_CountsOneAbandonedAndOneFailure() {
        CountDownLatch connectable = new CountDownLatch(1);
        try (RaiseBatcher batcher = new RaiseBatcher(() -> {
            Hang.await(connectable, "the caller giving up before the worker connects");
            throw new IllegalStateException("injected");
        }, 1, WAIT_BOUND, MarkerStore.RAISE_MARGIN, raiseFailures, waitTimeouts, raiseAbandoned, () -> 0L)) {
            RaiseBatcher.RaiseOutcome raised = batcher.raise(KEYS, ARGUMENTS);
            double failuresAtTheBound = raiseFailures.count();

            connectable.countDown();
            Hang.until(() -> raiseFailures.count() >= 1.0, "the worker counting the failed batch");

            assertThat(raised).isEqualTo(RaiseBatcher.RaiseOutcome.FAILED);
            assertThat(failuresAtTheBound).isZero();
            assertThat(raiseAbandoned.count()).isEqualTo(1.0);
        }
        assertThat(raiseFailures.count()).as("after close drained the queue").isEqualTo(1.0);
        assertThat(raiseAbandoned.count()).as("after close drained the queue").isEqualTo(1.0);
    }

    private enum WaitReply {
        ACKNOWLEDGES, NEVER, TIMES_OUT
    }

    private static final class FakeRedis implements AutoCloseable {

        private static final String SCRIPT_SHA = "0123456789abcdef0123456789abcdef01234567";

        private final WaitReply waitReply;
        private final boolean holdsEvalsha;
        private final Runnable onScriptLoad;
        private final ServerSocket listener;
        private final List<Socket> clients = new CopyOnWriteArrayList<>();
        private final List<List<String>> commands = new CopyOnWriteArrayList<>();
        private final CountDownLatch evalshaReceived = new CountDownLatch(1);
        private final CountDownLatch releaseEvalsha = new CountDownLatch(1);

        FakeRedis(WaitReply waitReply, boolean holdsEvalsha) throws IOException {
            this(waitReply, holdsEvalsha, () -> { });
        }

        FakeRedis(WaitReply waitReply, boolean holdsEvalsha, Runnable onScriptLoad) throws IOException {
            this.waitReply = waitReply;
            this.holdsEvalsha = holdsEvalsha;
            this.onScriptLoad = onScriptLoad;
            this.listener = new ServerSocket(0, 0, InetAddress.getLoopbackAddress());
            Thread acceptor = new Thread(this::accept, "fake-redis-accept");
            acceptor.setDaemon(true);
            acceptor.start();
        }

        RaiseBatcher.Endpoint endpoint() {
            String host = listener.getInetAddress().getHostAddress();
            return new RaiseBatcher.Endpoint(BoundedRedisConnections.redisClient(host, listener.getLocalPort()),
                    BoundedRedisConnections.redisUri(host, listener.getLocalPort()));
        }

        List<Long> waitTimeouts() {
            return commands.stream()
                    .filter(command -> command.get(0).equalsIgnoreCase(WAIT))
                    .map(command -> Long.parseLong(command.get(2)))
                    .toList();
        }

        @Override
        public void close() throws IOException {
            releaseEvalsha.countDown();
            listener.close();
            for (Socket client : clients) {
                client.close();
            }
        }

        private void accept() {
            try {
                while (!listener.isClosed()) {
                    Socket client = listener.accept();
                    clients.add(client);
                    Thread handler = new Thread(() -> serve(client), "fake-redis-client");
                    handler.setDaemon(true);
                    handler.start();
                }
            } catch (IOException closed) {
                return;
            }
        }

        private void serve(Socket client) {
            try (InputStream in = new BufferedInputStream(client.getInputStream());
                    OutputStream out = client.getOutputStream()) {
                List<String> command = readCommand(in);
                while (command != null) {
                    commands.add(command);
                    String reply = replyTo(command);
                    if (reply != null) {
                        out.write(reply.getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                    command = readCommand(in);
                }
            } catch (IOException closed) {
                return;
            }
        }

        private String replyTo(List<String> command) {
            return switch (command.get(0).toUpperCase(Locale.ROOT)) {
                case "HELLO" -> "-ERR unknown command 'HELLO'\r\n";
                case "PING" -> "+PONG\r\n";
                case "SCRIPT" -> {
                    onScriptLoad.run();
                    yield "$" + SCRIPT_SHA.length() + "\r\n" + SCRIPT_SHA + "\r\n";
                }
                case "EVALSHA" -> {
                    evalshaReceived.countDown();
                    if (holdsEvalsha) {
                        Hang.await(releaseEvalsha, "the test releasing the held EVALSHA");
                    }
                    yield ":1\r\n";
                }
                case WAIT -> switch (waitReply) {
                    case ACKNOWLEDGES -> ":1\r\n";
                    case NEVER -> null;
                    case TIMES_OUT -> ":0\r\n";
                };
                default -> "+OK\r\n";
            };
        }

        private static List<String> readCommand(InputStream in) throws IOException {
            String header = readLine(in);
            if (header == null) {
                return null;
            }
            int count = Integer.parseInt(header.substring(1));
            List<String> arguments = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int length = Integer.parseInt(readLine(in).substring(1));
                byte[] bytes = in.readNBytes(length + 2);
                arguments.add(new String(bytes, 0, length, StandardCharsets.UTF_8));
            }
            return arguments;
        }

        private static String readLine(InputStream in) throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int previous = -1;
            int next = in.read();
            while (next != -1) {
                if (previous == '\r' && next == '\n') {
                    byte[] bytes = line.toByteArray();
                    return new String(bytes, 0, bytes.length - 1, StandardCharsets.UTF_8);
                }
                line.write(next);
                previous = next;
                next = in.read();
            }
            return null;
        }
    }
}
