package org.danteplanner.backend.shared.gtid;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.danteplanner.backend.shared.MutableState;
import org.danteplanner.backend.shared.failure.CommandOutcome;
import org.danteplanner.backend.shared.failure.Option;

public class GtidWriteCapture {

    public sealed interface CaptureOutcome extends CommandOutcome {

        record Taken(String gtidSet) implements CaptureOutcome {
        }

        record NothingCaptured() implements CaptureOutcome {
        }
    }

    private sealed interface Window {

        record Closed() implements Window {
        }

        record Open(Set<String> gtids) implements Window {

            public Open {
                gtids = Set.copyOf(gtids);
            }
        }

        default Option<String> captured() {
            return switch (this) {
                case Closed closed -> new Option.None<>();
                case Open(Set<String> gtids) -> new Option.Some<>(gtids)
                        .filter(recorded -> !recorded.isEmpty())
                        .map(GtidWriteCapture::unionGtidSets);
            };
        }
    }

    private static final Set<String> EMPTY = Set.of();
    private static final String SOURCE_SEPARATOR = ",";
    private static final String SEGMENT_SEPARATOR = ":";
    private static final Comparator<KeyedInterval> BY_START = Comparator.comparingLong(KeyedInterval::start);

    private final Counter captures;

    @MutableState
    private final ThreadLocal<Window> window = ThreadLocal.withInitial(Window.Closed::new);

    public GtidWriteCapture(MeterRegistry meterRegistry) {
        this.captures = meterRegistry.counter("gtid.capture");
    }

    public void begin() {
        window.set(new Window.Open(EMPTY));
    }

    public void recordCommit(String gtid) {
        switch (window.get()) {
            case Window.Closed closed -> { }
            case Window.Open(Set<String> gtids) -> {
                Set<String> grown = new LinkedHashSet<>(gtids);
                grown.add(gtid.replaceAll("\\s+", ""));
                window.set(new Window.Open(grown));
                captures.increment();
            }
        }
    }

    public Option<String> pollCapturedGtid() {
        return window.get().captured();
    }

    public CaptureOutcome takeCapture() {
        return switch (pollCapturedGtid()) {
            case Option.Some<String>(String gtid) -> {
                window.set(new Window.Open(EMPTY));
                yield new CaptureOutcome.Taken(gtid);
            }
            case Option.None<String>() -> new CaptureOutcome.NothingCaptured();
        };
    }

    public void clear() {
        window.remove();
    }

    /**
     * A MySQL {@code gtid_set} string suitable for {@code WAIT_FOR_EXECUTED_GTID_SET} coalesces
     * adjacent or overlapping ranges from the same source uuid ({@code …:100} ∪ {@code …:101} =
     * {@code …:100-101}) and joins ranges from distinct sources comma-separated.
     */
    public static String unionGtidSets(Set<String> gtids) {
        Map<String, List<KeyedInterval>> intervalsByKey = gtids.stream()
                .flatMap(GtidWriteCapture::intervalsOf)
                .collect(Collectors.groupingBy(KeyedInterval::key, TreeMap::new, Collectors.toList()));
        return intervalsByKey.values().stream()
                .map(GtidWriteCapture::sourceSetText)
                .collect(Collectors.joining(SOURCE_SEPARATOR));
    }

    private static String sourceSetText(List<KeyedInterval> intervals) {
        List<KeyedInterval> sorted = intervals.stream().sorted(BY_START).toList();
        KeyedInterval open = sorted.getFirst();
        StringBuilder text = new StringBuilder(open.key());
        for (KeyedInterval next : sorted.subList(1, sorted.size())) {
            if (next.start() <= open.end() + 1) {
                open = open.reachingTo(next.end());
            } else {
                text.append(open.segment());
                open = next;
            }
        }
        return text.append(open.segment()).toString();
    }

    public static Stream<KeyedInterval> intervalsOf(String gtidSet) {
        return Arrays.stream(gtidSet.split(SOURCE_SEPARATOR)).flatMap(GtidWriteCapture::sourceIntervals);
    }

    public record KeyedInterval(String key, long start, long end) {

        private KeyedInterval reachingTo(long newEnd) {
            return new KeyedInterval(key, start, Math.max(end, newEnd));
        }

        private String segment() {
            return SEGMENT_SEPARATOR + start + "-" + end;
        }
    }

    private static Stream<KeyedInterval> sourceIntervals(String sourceSet) {
        String[] segments = sourceSet.trim().split(SEGMENT_SEPARATOR);
        String uuid = segments[0];
        String key = uuid;
        List<KeyedInterval> intervals = new ArrayList<>();
        for (int i = 1; i < segments.length; i++) {
            String segment = segments[i];
            if (Character.isDigit(segment.charAt(0))) {
                intervals.add(parseInterval(key, segment));
            } else {
                key = uuid + SEGMENT_SEPARATOR + segment.toLowerCase(Locale.ROOT);
            }
        }
        return intervals.stream();
    }

    private static KeyedInterval parseInterval(String key, String range) {
        int dash = range.indexOf('-');
        if (dash < 0) {
            long point = Long.parseLong(range);
            return new KeyedInterval(key, point, point);
        }
        return new KeyedInterval(key, Long.parseLong(range.substring(0, dash)), Long.parseLong(range.substring(dash + 1)));
    }
}
