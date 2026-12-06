package org.danteplanner.fixture.recordcopies;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public final class RecordCopiesFixtures {

    private RecordCopiesFixtures() {
    }

    public record RawList(List<String> items) {

        public static RawList of(List<String> items) {
            return new RawList(items);
        }
    }

    public record CopiedList(List<String> items) {

        public CopiedList {
            items = List.copyOf(items);
        }
    }

    public record WrappedList(List<String> items) {

        public WrappedList {
            items = Collections.unmodifiableList(items);
        }
    }

    public record ConditionallyCopied(List<String> items, int copies) {

        public ConditionallyCopied {
            if (copies > 0) {
                items = List.copyOf(items);
            }
        }
    }

    public record NeverBuiltButDelegating(List<String> items) {

        public NeverBuiltButDelegating() {
            this(new ArrayList<>());
        }
    }

    public record HelperCopiedMap(Map<String, List<String>> filters) {

        public HelperCopiedMap(Map<String, List<String>> filters) {
            this.filters = Map.copyOf(withoutEmpty(filters));
        }

        private static Map<String, List<String>> withoutEmpty(Map<String, List<String>> filters) {
            return filters.entrySet().stream()
                    .filter(entry -> !entry.getValue().isEmpty())
                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        }
    }

    public record ConcreteList(ArrayList<String> items) {
    }

    public record DeclaredIterable(Iterable<String> items) {
    }

    public record NeverBuilt(List<String> items) {
    }

    public sealed interface Shape {

        record Many(List<String> parts) implements Shape {
        }
    }

    public static final class Builders {

        private Builders() {
        }

        public static List<Object> all(List<String> items) {
            return List.of(
                    RawList.of(items),
                    new CopiedList(items),
                    new WrappedList(items),
                    new ConditionallyCopied(items, 1),
                    new HelperCopiedMap(Map.of("a", items)),
                    new ConcreteList(new ArrayList<>(items)),
                    new DeclaredIterable(items),
                    new Shape.Many(items));
        }
    }
}
