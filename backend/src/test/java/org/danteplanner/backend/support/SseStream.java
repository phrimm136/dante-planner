package org.danteplanner.backend.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.boot.test.context.TestComponent;

import jakarta.servlet.http.Cookie;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

public final class SseStream implements AutoCloseable {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final String CONNECTED_EVENT = "connected";

    private final Hang.Bound guard;
    private final HttpClient client;
    private final Stream<String> lines;
    private final BlockingQueue<Frame> frames = new LinkedBlockingQueue<>();
    private final String connected;
    private final Thread reader;
    private volatile RuntimeException ended;

    public record Frame(String event, String data) {
    }

    private SseStream(Hang.Bound guard, HttpClient client, HttpResponse<Stream<String>> response) {
        this.guard = guard;
        this.client = client;
        this.lines = response.body();
        this.reader = new Thread(this::read, readerName(response.uri()));
        reader.setDaemon(true);
        reader.start();
        this.connected = awaitConnected();
    }

    private String awaitConnected() {
        try {
            return next(CONNECTED_EVENT);
        } catch (RuntimeException | AssertionError notReady) {
            try {
                close();
            } catch (RuntimeException closeFailure) {
                notReady.addSuppressed(closeFailure);
            }
            throw notReady;
        }
    }

    public static SseStream user(int port, Cookie... cookies) {
        return open(port, "/api/sse/subscribe", cookies);
    }

    public static SseStream comments(int port, UUID plannerId, Cookie... cookies) {
        return open(port, "/api/planner/" + plannerId + "/comments/events", cookies);
    }

    private static SseStream open(int port, String path, Cookie... cookies) {
        return open(port, path, new Hang.Bound(Hang.GUARD), cookies);
    }

    static SseStream open(int port, String path, Hang.Bound guard, Cookie... cookies) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Accept", "text/event-stream")
                .timeout(CONNECT_TIMEOUT);
        if (cookies.length > 0) {
            request.header("Cookie", Arrays.stream(cookies)
                    .map(cookie -> cookie.getName() + "=" + cookie.getValue())
                    .collect(Collectors.joining("; ")));
        }
        HttpResponse<Stream<String>> response;
        try {
            response = client.send(request.GET().build(), HttpResponse.BodyHandlers.ofLines());
        } catch (IOException e) {
            client.shutdownNow();
            throw new UncheckedIOException("could not open the event stream " + path, e);
        } catch (InterruptedException e) {
            client.shutdownNow();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while opening the event stream " + path, e);
        }
        if (response.statusCode() != 200) {
            response.body().close();
            client.shutdownNow();
            throw new AssertionError("the event stream " + path + " answered " + response.statusCode());
        }
        return new SseStream(guard, client, response);
    }

    public static List<Frame> framesOf(SseEmitter emitter) throws Exception {
        FrameParser parser = new FrameParser();
        return wireOf(emitter).lines().map(parser::accept).flatMap(Optional::stream).toList();
    }

    public static String wireOf(SseEmitter emitter) throws Exception {
        return standaloneSetup(new Served(emitter)).build()
                .perform(get(Served.PATH))
                .andReturn().getResponse().getContentAsString();
    }

    @TestComponent
    @Controller
    static final class Served {

        static final String PATH = "/served";

        private final SseEmitter emitter;

        Served(SseEmitter emitter) {
            this.emitter = emitter;
        }

        @GetMapping(PATH)
        SseEmitter serve() {
            return emitter;
        }
    }

    static String readerName(URI uri) {
        return "sse-stream-reader " + uri;
    }

    public String connected() {
        return connected;
    }

    public String next(String event) {
        return next(event, data -> true);
    }

    public String next(String event, Predicate<String> data) {
        AtomicReference<String> match = new AtomicReference<>();
        try {
            guard.until(() -> {
                take(event, data).ifPresent(match::set);
                return match.get() != null;
            }, "a matching " + event + " frame");
        } catch (AssertionError hang) {
            if (ended != null) {
                hang.addSuppressed(ended);
            }
            throw hang;
        }
        return match.get();
    }

    public void awaitEnd() {
        Hang.ended(reader, "the server ending the event stream");
    }

    public boolean received(String event, Predicate<String> data) {
        return take(event, data).isPresent();
    }

    public List<Frame> framesThrough(String event, Predicate<String> data) {
        List<Frame> seen = new ArrayList<>();
        try {
            guard.until(() -> {
                for (Frame frame = frames.poll(); frame != null; frame = frames.poll()) {
                    seen.add(frame);
                    if (frame.event().equals(event) && data.test(frame.data())) {
                        return true;
                    }
                }
                return false;
            }, "a matching " + event + " frame");
        } catch (AssertionError hang) {
            if (ended != null) {
                hang.addSuppressed(ended);
            }
            throw hang;
        }
        return List.copyOf(seen);
    }

    private Optional<String> take(String event, Predicate<String> data) {
        for (Frame frame = frames.poll(); frame != null; frame = frames.poll()) {
            if (frame.event().equals(event) && data.test(frame.data())) {
                return Optional.of(frame.data());
            }
        }
        return Optional.empty();
    }

    @Override
    public void close() {
        lines.close();
        client.shutdownNow();
    }

    private void read() {
        FrameParser parser = new FrameParser();
        try {
            lines.forEach(line -> parser.accept(line).ifPresent(frames::add));
        } catch (UncheckedIOException | IllegalStateException closed) {
            ended = closed;
        }
    }

    static final class FrameParser {

        private String event;
        private final List<String> data = new ArrayList<>();

        Optional<Frame> accept(String line) {
            if (line.isEmpty()) {
                return dispatch();
            }
            if (line.startsWith(":")) {
                return Optional.empty();
            }
            int colon = line.indexOf(':');
            String field = colon < 0 ? line : line.substring(0, colon);
            String value = colon < 0 ? "" : line.substring(colon + 1);
            if (value.startsWith(" ")) {
                value = value.substring(1);
            }
            switch (field) {
                case "event" -> event = value;
                case "data" -> data.add(value);
                default -> {
                }
            }
            return Optional.empty();
        }

        private Optional<Frame> dispatch() {
            if (data.isEmpty()) {
                event = null;
                return Optional.empty();
            }
            Frame frame = new Frame(event == null ? "message" : event, String.join("\n", data));
            event = null;
            data.clear();
            return Optional.of(frame);
        }
    }
}
