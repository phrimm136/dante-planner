package org.danteplanner.backend.shared.sse;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.LifecycleAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;

import org.danteplanner.backend.shared.security.Viewer;
import org.junit.jupiter.api.Test;

import org.assertj.core.api.SoftAssertions;

import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.OwnThread;
import org.danteplanner.backend.support.SseStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SseShutdownDrainTest {

    private static final String PROFILE = "sse-shutdown-drain-probe";
    private static final long SHUTDOWN_PHASE_TIMEOUT_MS = 5_000;
    /** Well under the phase timeout, well over a context close with nothing in flight. */
    private static final long PROMPT_CLOSE_MS = 2_000;
    private static final int OPEN_STREAMS = 3;
    private static final List<Duration> DRAIN_RETRIES =
            List.of(Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofSeconds(15));
    static final Clock FIXED_CLOCK = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    @Test
    void contextClose_WhenStreamsAreOpen_CompletesEveryEmitterPromptly() throws Exception {
        int streams = OPEN_STREAMS;
        ServletWebServerApplicationContext context = start();
        ProbeSseService service = context.getBean(ProbeSseService.class);
        List<BufferedReader> bodies = openStreams(context.getWebServer().getPort(), streams);
        assertThat(service.openCount()).isEqualTo(streams);

        long started = System.nanoTime();
        context.close();
        long closeMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        SoftAssertions.assertSoftly(soft -> {
            soft.assertThat(closeMs).as("context close time with %d open streams", streams)
                    .isLessThan(PROMPT_CLOSE_MS);
            soft.assertThat(service.completed.getCount()).as("emitters left uncompleted after close").isZero();
            soft.assertThat(service.openCount()).as("registry entries left after close").isZero();
        });
        for (BufferedReader body : bodies) {
            body.close();
        }
    }

    @Test
    void contextClose_WhenStreamsAreOpen_TellsEachClientItsOwnDrawnRetryBeforeTheStreamEnds() throws Exception {
        ServletWebServerApplicationContext context = start();
        List<BufferedReader> bodies = openStreams(context.getWebServer().getPort(), OPEN_STREAMS);

        context.close();

        List<List<String>> rest = new ArrayList<>();
        for (BufferedReader body : bodies) {
            rest.add(Hang.get(OwnThread.supply(() -> readToEnd(body)), "a drained stream's end"));
            body.close();
        }
        assertThat(rest).satisfiesExactly(
                first -> assertThat(first).contains("retry:5000"),
                second -> assertThat(second).contains("retry:10000"),
                third -> assertThat(third).contains("retry:15000"));
    }

    @Test
    void onApplicationEvent_WhenOneEmittersSendThrows_StillSendsTheOthersTheirRetryAndCompletesAll() {
        ProbeSseService service = new ProbeSseService(new ScriptedStreamSpread(Duration.ofHours(1), DRAIN_RETRIES));
        RecordingEmitter before = new RecordingEmitter(Fate.ANSWERS);
        RecordingEmitter failing = new RecordingEmitter(Fate.THROWS);
        RecordingEmitter after = new RecordingEmitter(Fate.ANSWERS);
        service.connect(before);
        service.connect(failing);
        service.connect(after);

        try (GenericApplicationContext context = new GenericApplicationContext()) {
            service.onApplicationEvent(new ContextClosedEvent(context));
        }

        assertThat(before.sent).containsExactly("retry:5000\n\n");
        assertThat(after.sent).containsExactly("retry:15000\n\n");
        assertThat(List.of(before, failing, after)).allSatisfy(emitter ->
                assertThat(emitter.completedOn).as("completed").isNotEmpty());
        assertThat(service.openCount()).isZero();
    }

    @Test
    void onApplicationEvent_WhenTheWorkerHoldsTheDrainTasks_ReturnsOnlyAfterEveryTaskRan() {
        HeldWorker worker = new HeldWorker();
        ProbeSseService service =
                new ProbeSseService(new ScriptedStreamSpread(Duration.ofHours(1), DRAIN_RETRIES), worker);
        List<RecordingEmitter> streams = List.of(
                new RecordingEmitter(Fate.ANSWERS), new RecordingEmitter(Fate.ANSWERS), new RecordingEmitter(Fate.ANSWERS));
        streams.forEach(service::connect);

        try (GenericApplicationContext context = new GenericApplicationContext()) {
            Thread closing = new Thread(() -> service.onApplicationEvent(new ContextClosedEvent(context)), "closing");
            closing.start();
            Hang.until(() -> worker.handed.size() == OPEN_STREAMS, "one drain task handed to the worker per stream");

            assertThat(closing.isAlive()).as("the closing thread before the worker runs the drain tasks").isTrue();
            assertThat(streams).allSatisfy(stream -> assertThat(stream.completedOn).isEmpty());

            worker.release.countDown();
            Hang.ended(closing, "the closing thread, once every drain task ran");
            assertThat(streams).extracting(stream -> stream.sent)
                    .containsExactly(List.of("retry:5000\n\n"), List.of("retry:10000\n\n"), List.of("retry:15000\n\n"));
            assertThat(streams).allSatisfy(stream -> assertThat(stream.completedOn)
                    .singleElement().isIn(worker.handed).isNotSameAs(closing));
        }
        assertThat(service.openCount()).isZero();
    }

    @Test
    void onApplicationEvent_WhenTheWorkerRefusesTheDrainTasks_EndsEachStreamOnTheClosingThread() {
        TaskExecutor refusing = task -> {
            throw new TaskRejectedException("the worker has shut down");
        };
        ProbeSseService service =
                new ProbeSseService(new ScriptedStreamSpread(Duration.ofHours(1), DRAIN_RETRIES), refusing);
        RecordingEmitter first = new RecordingEmitter(Fate.ANSWERS);
        RecordingEmitter second = new RecordingEmitter(Fate.ANSWERS);
        service.connect(first);
        service.connect(second);

        try (GenericApplicationContext context = new GenericApplicationContext()) {
            service.onApplicationEvent(new ContextClosedEvent(context));
        }

        assertThat(first.sent).containsExactly("retry:5000\n\n");
        assertThat(second.sent).containsExactly("retry:10000\n\n");
        assertThat(List.of(first, second)).allSatisfy(stream ->
                assertThat(stream.completedOn).containsExactly(Thread.currentThread()));
        assertThat(service.openCount()).isZero();
    }

    @Test
    void subscribe_WhenTheDrainHasRun_ReturnsACompletedEmitterHoldingARetryFrame() throws Exception {
        ProbeSseService service = new ProbeSseService(new ScriptedStreamSpread(Duration.ofHours(1), DRAIN_RETRIES));
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            service.onApplicationEvent(new ContextClosedEvent(context));
        }

        SseEmitter emitter = service.subscribe();

        assertThat(SseStream.wireOf(emitter)).isEqualTo("retry:5000\n\n");
    }

    @Test
    void contextClose_WhenNoStreamIsOpen_ClosesPromptly() {
        ServletWebServerApplicationContext context = start();

        long started = System.nanoTime();
        context.close();
        long closeMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertThat(closeMs).as("context close time with no open streams").isLessThan(PROMPT_CLOSE_MS);
    }

    @Test
    void onApplicationEvent_WhenEmittersAlreadyCompletedOrErrored_CompletesTheOpenOnesWithoutThrowing() {
        ProbeSseService service = new ProbeSseService();
        SseEmitter completed = new SseEmitter();
        completed.complete();
        SseEmitter errored = new SseEmitter();
        errored.completeWithError(new IOException("peer gone"));
        SseEmitter open = new SseEmitter();
        service.connect(completed);
        service.connect(errored);
        service.connect(open);

        try (GenericApplicationContext context = new GenericApplicationContext()) {
            assertThatCode(() -> service.onApplicationEvent(new ContextClosedEvent(context)))
                    .doesNotThrowAnyException();
        }

        assertThatThrownBy(() -> open.send(SseEmitter.event().comment("heartbeat")))
                .as("a send after the drain finds the open emitter completed")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already completed");
    }

    @Test
    void subscribe_WhenTheDrainHasRun_ReturnsACompletedEmitterWithoutRegistering() throws Exception {
        ProbeSseService service = new ProbeSseService();
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            service.onApplicationEvent(new ContextClosedEvent(context));
        }

        SseEmitter emitter = service.subscribe();

        assertThatThrownBy(() -> emitter.send(SseEmitter.event().comment("heartbeat")))
                .as("a subscription after the drain is completed before it is returned")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already completed");
        assertThat(service.openCount()).as("registry entries after a post-drain subscription").isZero();
    }

    @Test
    void streamRequest_WhenTheDrainHasRun_EndsTheResponseInsteadOfHoldingItOpen() throws Exception {
        ServletWebServerApplicationContext context = start();
        ProbeSseService service = context.getBean(ProbeSseService.class);
        service.onApplicationEvent(new ContextClosedEvent(context));

        HttpRequest request = HttpRequest.newBuilder(streamUri(context.getWebServer().getPort())).GET().build();
        CompletableFuture<HttpResponse<String>> stream =
                HttpClient.newHttpClient().sendAsync(request, HttpResponse.BodyHandlers.ofString());

        Hang.get(stream, "a subscription after the drain ending instead of staying open for the SSE timeout");
        assertThat(service.openCount()).as("registry entries after a post-drain subscription").isZero();

        long started = System.nanoTime();
        context.close();
        long closeMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertThat(closeMs).as("context close time after a post-drain subscription").isLessThan(PROMPT_CLOSE_MS);
    }

    @Test
    void register_WhenTheDrainRunsMidRegistration_CompletesTheNewEmitterAfterItsDrawnRetry() throws Exception {
        ProbeSseService service = new ProbeSseService(new ScriptedStreamSpread(Duration.ofHours(1), DRAIN_RETRIES));
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            service.duringRegister = () -> service.onApplicationEvent(new ContextClosedEvent(context));

            SseEmitter emitter = service.subscribe();

            assertThatThrownBy(() -> emitter.send(SseEmitter.event().comment("heartbeat")))
                    .as("an emitter the drain's pass missed is completed by its own registration")
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("already completed");
            assertThat(SseStream.wireOf(emitter)).endsWith("event:connected\ndata:{}\n\nretry:5000\n\n");
        }
    }

    private static URI streamUri(int port) {
        return URI.create("http://localhost:" + port + "/probe/stream");
    }

    static URI streamUri(int port, UUID deviceId) {
        return URI.create(streamUri(port) + "/" + deviceId);
    }

    static ServletWebServerApplicationContext start() {
        return (ServletWebServerApplicationContext) new SpringApplicationBuilder(ProbeApplication.class)
                .web(WebApplicationType.SERVLET)
                .profiles(PROFILE)
                .properties(
                        "server.port=0",
                        "spring.lifecycle.timeout-per-shutdown-phase=" + SHUTDOWN_PHASE_TIMEOUT_MS + "ms",
                        "spring.main.banner-mode=off")
                .run();
    }

    private static List<String> readToEnd(BufferedReader reader) {
        try {
            List<String> lines = new ArrayList<>();
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                lines.add(line);
            }
            return lines;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<BufferedReader> openStreams(int port, int count) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        List<BufferedReader> bodies = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            HttpRequest request = HttpRequest.newBuilder(streamUri(port))
                    .timeout(Duration.ofSeconds(60))
                    .GET()
                    .build();
            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    client.send(request, HttpResponse.BodyHandlers.ofInputStream()).body(), StandardCharsets.UTF_8));
            String line;
            do {
                line = reader.readLine();
            } while (line != null && !line.startsWith("event:connected"));
            assertThat(line).as("connected event on stream %d", i).isNotNull();
            bodies.add(reader);
        }
        return bodies;
    }

    @ImportAutoConfiguration({
            LifecycleAutoConfiguration.class,
            TomcatServletWebServerAutoConfiguration.class,
            DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class,
            HttpMessageConvertersAutoConfiguration.class})
    static class ProbeApplication {

        @Bean
        ProbeSseService probeSseService() {
            return new ProbeSseService(new ScriptedStreamSpread(Duration.ofHours(1), DRAIN_RETRIES));
        }

        @Bean
        ProbeStreamController probeStreamController(ProbeSseService service) {
            return new ProbeStreamController(service);
        }
    }

    @Profile(PROFILE)
    @RestController
    static class ProbeStreamController {

        private final ProbeSseService service;

        ProbeStreamController(ProbeSseService service) {
            this.service = service;
        }

        @GetMapping("/probe/stream")
        SseEmitter stream() throws Exception {
            return service.subscribe();
        }

        @GetMapping("/probe/stream/{deviceId}")
        SseEmitter stream(@PathVariable UUID deviceId) throws Exception {
            return service.subscribe(deviceId);
        }
    }

    static class ProbeSseService extends AbstractSseService<String> {

        final CountDownLatch completed = new CountDownLatch(OPEN_STREAMS);
        Runnable duringRegister = () -> { };

        ProbeSseService() {
            this(new UniformStreamSpread());
        }

        ProbeSseService(StreamSpread spread) {
            this(spread, new SyncTaskExecutor());
        }

        ProbeSseService(StreamSpread spread, TaskExecutor worker) {
            super(StreamKind.USER, worker, spread, FIXED_CLOCK);
        }

        SseEmitter subscribe() throws Exception {
            return subscribe(UUID.randomUUID());
        }

        SseEmitter subscribe(UUID deviceId) throws Exception {
            SseEmitter emitter = register("probe", deviceId, new Viewer.Guest());
            emitter.onCompletion(completed::countDown);
            return emitter;
        }

        void connect(SseEmitter emitter) {
            emitters.computeIfAbsent("probe", k -> new CopyOnWriteArrayList<>())
                    .add(new EmitterEntry(UUID.randomUUID(), null, emitter, Instant.EPOCH));
        }

        int openCount() {
            return connectionCount("probe");
        }

        List<SseEmitter> openEmitters() {
            var connections = emitters.get("probe");
            return connections == null ? List.of() : connections.stream().map(EmitterEntry::emitter).toList();
        }

        @Override
        protected void beforeRegister(String key, CopyOnWriteArrayList<EmitterEntry> connections) {
            duringRegister.run();
        }
    }

    private static final class HeldWorker implements TaskExecutor {

        private final CountDownLatch release = new CountDownLatch(1);
        private final List<Thread> handed = new CopyOnWriteArrayList<>();

        @Override
        public void execute(Runnable task) {
            Thread runner = new Thread(() -> {
                Hang.await(release, "the test releasing the worker");
                task.run();
            }, "held-worker-" + handed.size());
            handed.add(runner);
            runner.start();
        }
    }

    private enum Fate {
        ANSWERS,
        THROWS
    }

    private static final class RecordingEmitter extends SseEmitter {

        private final Fate fate;
        private final List<String> sent = new CopyOnWriteArrayList<>();
        private final List<Thread> completedOn = new CopyOnWriteArrayList<>();

        private RecordingEmitter(Fate fate) {
            this.fate = fate;
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            switch (fate) {
                case ANSWERS -> sent.add(builder.build().stream()
                        .map(part -> part.getData().toString())
                        .collect(Collectors.joining()));
                case THROWS -> throw new IOException("peer gone");
            }
        }

        @Override
        public void complete() {
            completedOn.add(Thread.currentThread());
            super.complete();
        }
    }
}
