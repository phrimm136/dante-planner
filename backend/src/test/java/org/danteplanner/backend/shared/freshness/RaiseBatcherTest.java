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
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;

import org.danteplanner.backend.shared.config.BoundedRedisConnections;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LogCapture;
import org.danteplanner.backend.support.OwnThread;
import org.danteplanner.backend.support.RealClockBounds;

import static org.assertj.core.api.Assertions.assertThat;

class RaiseBatcherTest {

    private static final Duration ROOMY_BOUND = RealClockBounds.ROOMY_WAIT_BOUND.plus(MarkerStore.RAISE_MARGIN);
    private static final LongSupplier STOPPED_CLOCK = () -> 0L;
    private static final RaiseBatcher.CallerBound UNTIL_LANDED =
            (raised, bound) -> Hang.get(raised, "the raise landing");
    private static final String[] KEYS = {new FreshnessScope.Global().key()};
    private static final String[] ARGUMENTS = {"3600000", "3e11fa47-71ca-11e1-9e33-c80aa9429562", "7"};
    private static final String WAIT = "WAIT";
    private static final String EVALSHA = "EVALSHA";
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
        try (FakeRedis redis = new FakeRedis(WaitReply.ACKNOWLEDGES, EvalshaReply.LANDS);
                RaiseBatcher batcher = batcher(() -> {
                    workers.add(Thread.currentThread());
                    if (endpoints.getAndIncrement() == 0) {
                        throw new IllegalStateException("injected");
                    }
                    return redis.endpoint();
                }, STOPPED_CLOCK, UNTIL_LANDED)) {
            RaiseBatcher.RaiseOutcome first = batcher.raise(KEYS, ARGUMENTS);
            double failuresAfterFirst = raiseFailures.count();

            RaiseBatcher.RaiseOutcome second = batcher.raise(KEYS, ARGUMENTS);

            assertThat(first).isEqualTo(RaiseBatcher.RaiseOutcome.FAILED);
            assertThat(failuresAfterFirst).isEqualTo(1.0);
            assertThat(second).isEqualTo(RaiseBatcher.RaiseOutcome.RAISED);
            assertThat(raiseFailures.count()).isEqualTo(1.0);
            assertThat(raiseAbandoned.count()).as("a raise that failed or was acknowledged in time").isZero();
            assertThat(workers).hasSize(2).containsOnly(workers.get(0));
        }
    }

    @Test
    void raise_WhenRedisRepliesToTheBatchWithAnError_ReleasesItsCallerWithTheFailure() throws IOException {
        try (FakeRedis redis = new FakeRedis(WaitReply.ACKNOWLEDGES, EvalshaReply.ERROR);
                RaiseBatcher batcher = batcher(redis::endpoint, STOPPED_CLOCK, UNTIL_LANDED)) {
            RaiseBatcher.RaiseOutcome raised = batcher.raise(KEYS, ARGUMENTS);

            assertThat(raised).isEqualTo(RaiseBatcher.RaiseOutcome.FAILED);
            assertThat(raiseFailures.count()).isEqualTo(1.0);
            assertThat(raiseAbandoned.count()).isZero();
            assertThat(redis.commands).filteredOn(command -> command.get(0).equalsIgnoreCase(EVALSHA)).hasSize(1);
        }
    }

    @Test
    void raise_WhenTheWorkerDied_LogsTheDeathAndStartsANewWorkerThatRaises() throws Exception {
        List<Thread> workers = new CopyOnWriteArrayList<>();
        try (LogCapture logs = LogCapture.onThread(RaiseBatcher.THREAD_NAME, RaiseBatcher.class);
                FakeRedis redis = new FakeRedis(WaitReply.ACKNOWLEDGES, EvalshaReply.LANDS);
                RaiseBatcher batcher = batcher(() -> {
                    workers.add(Thread.currentThread());
                    if (workers.size() == 1) {
                        throw new StackOverflowError("injected");
                    }
                    return redis.endpoint();
                }, STOPPED_CLOCK, UNTIL_LANDED)) {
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
    void raise_WhenTheBatcherIsClosed_ReturnsFailedAndStartsNoWorker() {
        AtomicInteger endpoints = new AtomicInteger();
        RaiseBatcher batcher = batcher(() -> {
            endpoints.incrementAndGet();
            throw new IllegalStateException("no endpoint after close");
        }, STOPPED_CLOCK, UNTIL_LANDED);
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
        try (FakeRedis redis = new FakeRedis(WaitReply.NEVER, EvalshaReply.HELD);
                RaiseBatcher batcher = batcher(() -> {
                    worker.set(Thread.currentThread());
                    return redis.endpoint();
                }, now::get, UNTIL_LANDED)) {
            CompletableFuture<RaiseBatcher.RaiseOutcome> raised = OwnThread.supply(() -> batcher.raise(KEYS, ARGUMENTS));
            Hang.await(redis.evalshaReceived, "the fake receiving EVALSHA");
            Hang.until(() -> worker.get().getState() == Thread.State.TIMED_WAITING, "the worker parking on the reply");

            now.set(ROOMY_BOUND.multipliedBy(2).toNanos());
            redis.releaseEvalsha.countDown();
            RaiseBatcher.RaiseOutcome result = Hang.get(raised, "the held raise after release");

            assertThat(result).isEqualTo(RaiseBatcher.RaiseOutcome.RAISED);
            assertThat(waitTimeouts.count()).isEqualTo(1.0);
            assertThat(raiseFailures.count()).as("a raise that awaited the unanswered WAIT").isZero();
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
        try (FakeRedis redis = new FakeRedis(WaitReply.TIMES_OUT, EvalshaReply.LANDS,
                () -> now.addAndGet(connectCost.toNanos()));
                RaiseBatcher batcher = batcher(redis::endpoint, now::get, UNTIL_LANDED)) {
            RaiseBatcher.RaiseOutcome raised = batcher.raise(KEYS, ARGUMENTS);

            assertThat(redis.waitTimeouts())
                    .containsExactly(ROOMY_BOUND.minus(connectCost).minus(MarkerStore.RAISE_MARGIN).toMillis());
            assertThat(raised).isEqualTo(RaiseBatcher.RaiseOutcome.RAISED);
            assertThat(waitTimeouts.count()).isEqualTo(1.0);
            assertThat(raiseFailures.count()).isZero();
        }
    }

    @Test
    void raise_WhenConnectingLeftNoMoreThanTheMargin_SendsNoWaitAndCountsAWaitTimeout() throws Exception {
        Duration roomyMargin = RealClockBounds.ROOMY_WAIT_BOUND;
        Duration connectCost = RealClockBounds.ROOMY_WAIT_BOUND.plusMillis(100);
        AtomicLong now = new AtomicLong();
        try (FakeRedis redis = new FakeRedis(WaitReply.TIMES_OUT, EvalshaReply.LANDS,
                () -> now.addAndGet(connectCost.toNanos()));
                RaiseBatcher batcher = new RaiseBatcher(redis::endpoint, 1, RealClockBounds.ROOMY_WAIT_BOUND,
                        roomyMargin, raiseFailures, waitTimeouts, raiseAbandoned, now::get, UNTIL_LANDED)) {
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
        ScriptedCallerBound callerBound = new ScriptedCallerBound();
        try (FakeRedis redis = new FakeRedis(WaitReply.ACKNOWLEDGES, EvalshaReply.HELD);
                RaiseBatcher batcher = batcher(redis::endpoint, STOPPED_CLOCK, callerBound)) {
            CompletableFuture<RaiseBatcher.RaiseOutcome> abandoning =
                    OwnThread.supply(() -> batcher.raise(KEYS, ARGUMENTS));
            Hang.await(redis.evalshaReceived, "the batch reaching Redis");
            callerBound.elapseTheWaitingBound();
            RaiseBatcher.RaiseOutcome abandoned = Hang.get(abandoning, "the caller giving up at its bound");
            double abandonedAtTheBound = raiseAbandoned.count();

            redis.releaseEvalsha.countDown();
            RaiseBatcher.RaiseOutcome landed = Hang.get(callerBound.awaited.get(0), "the abandoned batch's reply");
            RaiseBatcher.RaiseOutcome next = batcher.raise(KEYS, ARGUMENTS);

            assertThat(abandoned).isEqualTo(RaiseBatcher.RaiseOutcome.FAILED);
            assertThat(abandonedAtTheBound).isEqualTo(1.0);
            assertThat(landed).isEqualTo(RaiseBatcher.RaiseOutcome.RAISED);
            assertThat(next).isEqualTo(RaiseBatcher.RaiseOutcome.RAISED);
            assertThat(callerBound.bounds).containsExactly(ROOMY_BOUND, ROOMY_BOUND);
            assertThat(redis.commands)
                    .as("the abandoned raise and the one after it")
                    .filteredOn(command -> command.get(0).equalsIgnoreCase(EVALSHA))
                    .hasSize(2);
            assertThat(raiseAbandoned.count()).isEqualTo(1.0);
            assertThat(raiseFailures.count()).isZero();
            assertThat(waitTimeouts.count()).isZero();
        }
    }

    @Test
    void raise_WhenTheCallersBoundPassesWhileTheWorkerConnects_CountsOneAbandonedAndLaterRaisesStillRaise()
            throws Exception {
        CountDownLatch connectable = new CountDownLatch(1);
        ScriptedCallerBound callerBound = new ScriptedCallerBound();
        try (FakeRedis redis = new FakeRedis(WaitReply.ACKNOWLEDGES, EvalshaReply.LANDS);
                RaiseBatcher batcher = batcher(() -> {
                    Hang.await(connectable, "the caller giving up before the worker connects");
                    return redis.endpoint();
                }, STOPPED_CLOCK, callerBound)) {
            CompletableFuture<RaiseBatcher.RaiseOutcome> abandoning =
                    OwnThread.supply(() -> batcher.raise(KEYS, ARGUMENTS));
            callerBound.elapseTheWaitingBound();
            RaiseBatcher.RaiseOutcome abandoned = Hang.get(abandoning, "the caller giving up at its bound");
            double abandonedAtTheBound = raiseAbandoned.count();
            List<List<String>> sentAtTheBound = List.copyOf(redis.commands);
            connectable.countDown();
            Hang.until(() -> redis.commands.stream().anyMatch(command -> command.get(0).equalsIgnoreCase(EVALSHA)),
                    "the abandoned raise landing on the worker's first connection");

            RaiseBatcher.RaiseOutcome next = batcher.raise(KEYS, ARGUMENTS);

            assertThat(abandoned).isEqualTo(RaiseBatcher.RaiseOutcome.FAILED);
            assertThat(abandonedAtTheBound).isEqualTo(1.0);
            assertThat(sentAtTheBound).isEmpty();
            assertThat(next).isEqualTo(RaiseBatcher.RaiseOutcome.RAISED);
            assertThat(redis.commands)
                    .as("the abandoned raise and the one after it")
                    .filteredOn(command -> command.get(0).equalsIgnoreCase(EVALSHA))
                    .hasSize(2);
            assertThat(raiseAbandoned.count()).isEqualTo(1.0);
            assertThat(raiseFailures.count()).isZero();
            assertThat(waitTimeouts.count()).isZero();
        }
    }

    @Test
    void raise_WhenTheCallersBoundPassesAndItsBatchThenFails_CountsOneAbandonedAndOneFailure() throws Exception {
        CountDownLatch connectable = new CountDownLatch(1);
        ScriptedCallerBound callerBound = new ScriptedCallerBound();
        try (RaiseBatcher batcher = batcher(() -> {
            Hang.await(connectable, "the caller giving up before the worker connects");
            throw new IllegalStateException("injected");
        }, STOPPED_CLOCK, callerBound)) {
            CompletableFuture<RaiseBatcher.RaiseOutcome> abandoning =
                    OwnThread.supply(() -> batcher.raise(KEYS, ARGUMENTS));
            callerBound.elapseTheWaitingBound();
            RaiseBatcher.RaiseOutcome raised = Hang.get(abandoning, "the caller giving up at its bound");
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

    @Test
    void replicationWait_WhenTheDeadlineLeavesMoreThanTheBound_WaitsTheWholeBound() {
        assertThat(RaiseBatcher.ReplicationWait.of(Duration.ofSeconds(1), Duration.ofMillis(500), 1_500_000_000L, 0L))
                .isEqualTo(new RaiseBatcher.ReplicationWait.Within(1000));
    }

    @Test
    void replicationWait_WhenTheDeadlineLeavesLessThanTheBound_WaitsWhatIsLeftAfterTheMargin() {
        assertThat(RaiseBatcher.ReplicationWait.of(Duration.ofSeconds(1), Duration.ofMillis(500), 1_750_000_000L,
                1_000_000_000L)).isEqualTo(new RaiseBatcher.ReplicationWait.Within(250));
    }

    @Test
    void replicationWait_WhenLessThanAMillisecondIsLeft_WaitsOneMillisecond() {
        assertThat(RaiseBatcher.ReplicationWait.of(Duration.ofSeconds(1), Duration.ofMillis(500), 500_300_000L, 0L))
                .isEqualTo(new RaiseBatcher.ReplicationWait.Within(1));
    }

    @Test
    void replicationWait_WhenTheMarginUsesUpTheDeadline_IsSkipped() {
        assertThat(RaiseBatcher.ReplicationWait.of(Duration.ofSeconds(1), Duration.ofMillis(500), 500_000_000L, 0L))
                .isEqualTo(new RaiseBatcher.ReplicationWait.Skip());
    }

    @Test
    void replicationWait_WhenTheDeadlineIsInsideTheMargin_IsSkipped() {
        assertThat(RaiseBatcher.ReplicationWait.of(Duration.ofSeconds(1), Duration.ofMillis(500), 400_000_000L, 0L))
                .isEqualTo(new RaiseBatcher.ReplicationWait.Skip());
    }

    private RaiseBatcher batcher(Supplier<RaiseBatcher.Endpoint> endpoints, LongSupplier clock,
            RaiseBatcher.CallerBound callerBound) {
        return new RaiseBatcher(endpoints, 1, RealClockBounds.ROOMY_WAIT_BOUND, MarkerStore.RAISE_MARGIN,
                raiseFailures, waitTimeouts, raiseAbandoned, clock, callerBound);
    }

    private static final class ScriptedCallerBound implements RaiseBatcher.CallerBound {

        private final BlockingQueue<CompletableFuture<Void>> waiting = new LinkedBlockingQueue<>();
        private final List<CompletableFuture<RaiseBatcher.RaiseOutcome>> awaited = new CopyOnWriteArrayList<>();
        private final List<Duration> bounds = new CopyOnWriteArrayList<>();

        @Override
        public RaiseBatcher.RaiseOutcome await(CompletableFuture<RaiseBatcher.RaiseOutcome> raised, Duration bound)
                throws TimeoutException, ExecutionException, InterruptedException {
            CompletableFuture<Void> elapsed = new CompletableFuture<>();
            awaited.add(raised);
            bounds.add(bound);
            waiting.add(elapsed);
            Hang.get(CompletableFuture.anyOf(raised, elapsed), "the raise landing or the test elapsing its bound");
            if (raised.isDone()) {
                return raised.get();
            }
            throw new TimeoutException("the test elapsed the caller's bound");
        }

        void elapseTheWaitingBound() {
            Hang.until(() -> !waiting.isEmpty(), "a caller waiting on its bound");
            waiting.remove().complete(null);
        }
    }

    private enum WaitReply {
        ACKNOWLEDGES, NEVER, TIMES_OUT
    }

    private enum EvalshaReply {
        LANDS, HELD, ERROR
    }

    private static final class FakeRedis implements AutoCloseable {

        private static final String SCRIPT_SHA = "0123456789abcdef0123456789abcdef01234567";

        private final WaitReply waitReply;
        private final EvalshaReply evalshaReply;
        private final Runnable onScriptLoad;
        private final ServerSocket listener;
        private final List<Socket> clients = new CopyOnWriteArrayList<>();
        private final List<List<String>> commands = new CopyOnWriteArrayList<>();
        private final CountDownLatch evalshaReceived = new CountDownLatch(1);
        private final CountDownLatch releaseEvalsha = new CountDownLatch(1);

        FakeRedis(WaitReply waitReply, EvalshaReply evalshaReply) throws IOException {
            this(waitReply, evalshaReply, () -> { });
        }

        FakeRedis(WaitReply waitReply, EvalshaReply evalshaReply, Runnable onScriptLoad) throws IOException {
            this.waitReply = waitReply;
            this.evalshaReply = evalshaReply;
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
                case EVALSHA -> {
                    evalshaReceived.countDown();
                    yield switch (evalshaReply) {
                        case LANDS -> ":1\r\n";
                        case HELD -> {
                            Hang.await(releaseEvalsha, "the test releasing the held EVALSHA");
                            yield ":1\r\n";
                        }
                        case ERROR -> "-ERR injected\r\n";
                    };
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
