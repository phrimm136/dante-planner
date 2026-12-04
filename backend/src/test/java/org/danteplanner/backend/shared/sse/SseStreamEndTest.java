package org.danteplanner.backend.shared.sse;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;

import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.stereotype.Controller;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import org.junit.jupiter.api.Test;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;

import org.danteplanner.backend.shared.security.Viewer;
import org.danteplanner.backend.support.LogCapture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class SseStreamEndTest {

    private static final String KEY = "probe";
    private static final UUID DEVICE = UUID.fromString("00000000-0000-0000-0000-0000000000c3");
    private static final Duration AGE = Duration.ofSeconds(118);
    private static final String SUBSCRIBED = "SSE subscribed: stream=user key=probe device=" + DEVICE;
    private static final String ENDED = "SSE ended: stream=user key=probe device=" + DEVICE + " cause=%s age=118s";

    private final MovingClock clock = new MovingClock();
    private final ProbeSseService service = new ProbeSseService(clock);

    @Test
    void register_WhenTheSpreadDrawsFiftyMinutes_GivesTheEmitterThatTimeout() throws IOException {
        ProbeSseService lasting = new ProbeSseService(ScriptedStreamSpread.lasting(Duration.ofMinutes(50)), clock);

        SseEmitter emitter = lasting.register(KEY, DEVICE, new Viewer.Guest());

        assertThat(emitter.getTimeout()).isEqualTo(3_000_000L);
    }

    @Test
    void completion_WhenTheContainerCompletesTheStream_LogsCompletedWithItsAge() throws Exception {
        Served served = serve();
        clock.advance(AGE);

        List<String> lines = infoLines(served::complete);

        assertThat(lines).containsExactly(ENDED.formatted("COMPLETED"));
    }

    @Test
    void timeout_WhenTheContainerTimesTheStreamOut_LogsTimedOutWithItsAge() throws Exception {
        Served served = serve();
        clock.advance(AGE);

        List<String> lines = infoLines(served::timeOut);

        assertThat(lines).containsExactly(ENDED.formatted("TIMED_OUT"));
    }

    @Test
    void error_WhenTheContainerReportsAnError_LogsErroredWithItsAge() throws Exception {
        Served served = serve();
        clock.advance(AGE);

        List<String> lines = infoLines(served::fail);

        assertThat(lines).containsExactly(ENDED.formatted("ERRORED"));
    }

    @Test
    void register_WhenTheHookAfterRegistrationThrows_LogsRegistrationFailed() {
        IllegalStateException failure = new IllegalStateException("settings read failed");
        service.afterRegistration = () -> {
            throw failure;
        };

        List<String> lines = infoLines(() ->
                assertThatThrownBy(() -> service.register(KEY, DEVICE, new Viewer.Guest())).isSameAs(failure));

        assertThat(lines).containsExactly(
                SUBSCRIBED,
                "SSE ended: stream=user key=probe device=" + DEVICE + " cause=REGISTRATION_FAILED age=0s");
    }

    @Test
    void register_WhenTheServiceIsServing_LogsOneSubscribedLine() {
        List<String> lines = infoLines(() -> service.register(KEY, DEVICE, new Viewer.Guest()));

        assertThat(lines).containsExactly(SUBSCRIBED);
    }

    @Test
    void register_WhenTheServiceIsClosing_LogsNeitherASubscribedNorAnEndedLine() {
        service.drain();

        List<String> lines = infoLines(() -> service.register(KEY, DEVICE, new Viewer.Guest()));

        assertThat(lines).isEmpty();
    }

    @Test
    void heartbeat_WhenTheSendFails_LogsHeartbeatFailedWithItsAge() throws IOException {
        service.register(KEY, DEVICE, new Viewer.Guest()).complete();
        clock.advance(AGE);

        List<String> lines = infoLines(service::sweepHeartbeatConnections);

        assertThat(lines).containsExactly(ENDED.formatted("HEARTBEAT_FAILED"));
    }

    @Test
    void probe_WhenTheSendFails_LogsProbeFailedWithItsAge() throws IOException {
        service.register(KEY, DEVICE, new Viewer.Guest()).complete();
        clock.advance(AGE);

        List<String> lines = infoLines(service::cleanupConnections);

        assertThat(lines).containsExactly(ENDED.formatted("PROBE_FAILED"));
    }

    @Test
    void eventSend_WhenTheSendFails_LogsSendFailedWithItsAge() throws IOException {
        service.register(KEY, DEVICE, new Viewer.Guest()).complete();
        clock.advance(AGE);

        List<String> lines = infoLines(service::sendEvent);

        assertThat(lines).containsExactly(ENDED.formatted("SEND_FAILED"));
    }

    @Test
    void drain_WhenTheContextCloses_LogsDrainedWithItsAge() throws IOException {
        service.register(KEY, DEVICE, new Viewer.Guest());
        clock.advance(AGE);

        List<String> lines = infoLines(service::drain);

        assertThat(lines).containsExactly(ENDED.formatted("DRAINED"));
    }

    @Test
    void completion_WhenItFollowsTheDrainThatAlreadyEndedTheStream_LogsNothingMore() throws Exception {
        Served served = serve();
        clock.advance(AGE);

        List<String> lines = infoLines(() -> {
            service.drain();
            served.complete();
        });

        assertThat(lines).containsExactly(ENDED.formatted("DRAINED"));
    }

    @Test
    void endMatching_WhenTheSessionEnds_LogsSessionEndedWithItsAge() throws IOException {
        service.register(KEY, DEVICE, new Viewer.Guest());
        clock.advance(AGE);

        List<String> lines = infoLines(service::endSession);

        assertThat(lines).containsExactly(ENDED.formatted("SESSION_ENDED"));
    }

    @Test
    void completion_WhenItFollowsTheSessionEndThatAlreadyEndedTheStream_LogsNothingMore() throws Exception {
        Served served = serve();
        clock.advance(AGE);

        List<String> lines = infoLines(() -> {
            service.endSession();
            served.complete();
        });

        assertThat(lines).containsExactly(ENDED.formatted("SESSION_ENDED"));
    }

    @Test
    void endMatching_WhenTheKeyHoldsNoStream_LogsNothing() {
        List<String> lines = infoLines(service::endSession);

        assertThat(lines).isEmpty();
    }

    @Test
    void remove_WhenTheEntryIsAlreadyGone_LogsOnce() throws IOException {
        service.register(KEY, DEVICE, new Viewer.Guest());
        AbstractSseService.EmitterEntry entry = service.onlyEntry();

        List<String> lines = infoLines(() -> {
            service.remove(KEY, entry, AbstractSseService.StreamEnd.SEND_FAILED);
            service.remove(KEY, entry, AbstractSseService.StreamEnd.COMPLETED);
        });

        assertThat(lines).containsExactly(
                "SSE ended: stream=user key=probe device=" + DEVICE + " cause=SEND_FAILED age=0s");
    }

    private Served serve() throws Exception {
        SseEmitter emitter = service.register(KEY, DEVICE, new Viewer.Guest());
        MvcResult result = standaloneSetup(new Serving(emitter)).build().perform(get(Serving.PATH)).andReturn();
        return new Served((MockAsyncContext) result.getRequest().getAsyncContext());
    }

    private static List<String> infoLines(ThrowingAction action) {
        try (LogCapture capture = LogCapture.onThisThread(AbstractSseService.class)) {
            action.run();
            return capture.at(Level.INFO).stream().map(ILoggingEvent::getFormattedMessage).toList();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @FunctionalInterface
    private interface ThrowingAction {
        void run() throws Exception;
    }

    /** Raises the servlet container's async events on a stream MockMvc is serving. */
    private record Served(MockAsyncContext context) {

        void complete() {
            context.complete();
        }

        void timeOut() throws IOException {
            for (AsyncListener listener : context.getListeners()) {
                listener.onTimeout(new AsyncEvent(context));
            }
        }

        void fail() throws IOException {
            for (AsyncListener listener : context.getListeners()) {
                listener.onError(new AsyncEvent(context, new IOException("Broken pipe")));
            }
        }
    }

    @Controller
    private static final class Serving {

        static final String PATH = "/served";

        private final SseEmitter emitter;

        private Serving(SseEmitter emitter) {
            this.emitter = emitter;
        }

        @GetMapping(PATH)
        SseEmitter serve() {
            return emitter;
        }
    }

    private static final class MovingClock extends Clock {

        private Instant now = Instant.parse("2026-12-01T00:00:00Z");

        void advance(Duration step) {
            now = now.plus(step);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException("the registry reads instants only");
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static final class ProbeSseService extends AbstractSseService<String> {

        private Runnable afterRegistration = () -> { };

        private ProbeSseService(Clock clock) {
            this(new UniformStreamSpread(), clock);
        }

        private ProbeSseService(StreamSpread spread, Clock clock) {
            super(StreamKind.USER, new SyncTaskExecutor(), spread, clock);
        }

        private EmitterEntry onlyEntry() {
            return emitters.get(KEY).getFirst();
        }

        private void sendEvent() {
            new CopyOnWriteArrayList<>(emitters.get(KEY)).forEach(entry ->
                    deliver(KEY, entry, SseEmitter.event().name("comment:added").data("{}"), StreamEnd.SEND_FAILED));
        }

        private void endSession() {
            endMatching(KEY, entry -> true, StreamEnd.SESSION_ENDED);
        }

        private void drain() {
            try (GenericApplicationContext context = new GenericApplicationContext()) {
                onApplicationEvent(new ContextClosedEvent(context));
            }
        }

        @Override
        protected void afterRegister(String key) {
            afterRegistration.run();
        }
    }
}
