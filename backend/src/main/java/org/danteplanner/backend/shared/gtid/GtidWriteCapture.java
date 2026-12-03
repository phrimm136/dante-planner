package org.danteplanner.backend.shared.gtid;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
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

    private static final Set<String> EMPTY = Set.of();
    private static final String SOURCE_SEPARATOR = ",";
    private static final String SEGMENT_SEPARATOR = ":";

    private final Counter captures;

    @MutableState
    private final ThreadLocal<Set<String>> accumulator = new ThreadLocal<>();

    public GtidWriteCapture(MeterRegistry meterRegistry) {
        this.captures = meterRegistry.counter("gtid.capture");
    }

    public void begin() {
        accumulator.set(EMPTY);
    }

    public boolean isWindowOpen() {
        return accumulator.get() != null;
    }

    public void recordCommit(String gtid) {
        Set<String> acc = accumulator.get();
        if (acc == null) {
            return;
        }
        Set<String> grown = new LinkedHashSet<>(acc);
        grown.add(gtid.replaceAll("\\s+", ""));
        accumulator.set(Collections.unmodifiableSet(grown));
        captures.increment();
    }

    public Option<String> pollCapturedGtid() {
        return Option.fromNullable(accumulator.get())
                .filter(acc -> !acc.isEmpty())
                .map(GtidWriteCapture::unionGtidSets);
    }

    public CaptureOutcome takeCapture() {
        return switch (pollCapturedGtid()) {
            case Option.Some<String>(String gtid) -> {
                accumulator.set(EMPTY);
                yield new CaptureOutcome.Taken(gtid);
            }
            case Option.None<String>() -> new CaptureOutcome.NothingCaptured();
        };
    }

    public void clear() {
        accumulator.remove();
    }

    /**
     * A MySQL {@code gtid_set} string suitable for {@code WAIT_FOR_EXECUTED_GTID_SET} coalesces
     * adjacent or overlapping ranges from the same source uuid ({@code …:100} ∪ {@code …:101} =
     * {@code …:100-101}) and joins ranges from distinct sources comma-separated.
     */
    public static String unionGtidSets(Set<String> gtids) {
        Map<String, List<long[]>> intervalsByKey = new TreeMap<>();
        gtids.stream().flatMap(GtidWriteCapture::intervalsOf).forEach(interval -> intervalsByKey
                .computeIfAbsent(interval.key(), key -> new ArrayList<>())
                .add(new long[] {interval.start(), interval.end()}));
        StringBuilder result = new StringBuilder();
        for (Map.Entry<String, List<long[]>> entry : intervalsByKey.entrySet()) {
            if (result.length() > 0) {
                result.append(',');
            }
            result.append(entry.getKey());
            for (long[] interval : coalesce(entry.getValue())) {
                result.append(':').append(interval[0]).append('-').append(interval[1]);
            }
        }
        return result.toString();
    }

    public static Stream<KeyedInterval> intervalsOf(String gtidSet) {
        return Arrays.stream(gtidSet.split(SOURCE_SEPARATOR)).flatMap(GtidWriteCapture::sourceIntervals);
    }

    public record KeyedInterval(String key, long start, long end) {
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

    private static List<long[]> coalesce(List<long[]> intervals) {
        intervals.sort(Comparator.comparingLong(interval -> interval[0]));
        List<long[]> merged = new ArrayList<>();
        for (long[] interval : intervals) {
            long[] last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last != null && interval[0] <= last[1] + 1) {
                last[1] = Math.max(last[1], interval[1]);
            } else {
                merged.add(new long[] {interval[0], interval[1]});
            }
        }
        return merged;
    }
}
