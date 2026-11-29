package org.danteplanner.fixture.mutablestate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import org.danteplanner.backend.shared.MutableState;

public final class MutableStateFixtures {

    private MutableStateFixtures() {
    }

    @Component
    public static final class Holders {

        private final ArrayList<String> arrayList = new ArrayList<>();

        @MutableState
        private final ArrayList<String> declared = new ArrayList<>();

        private final List<String> builtList = new ArrayList<>();

        private List<String> reassignable = List.of();

        private final List<String> copied;

        private final String[] labels = {"a"};

        private final AtomicInteger counter = new AtomicInteger();

        private final List<String> injected;

        private final Map<String, Integer> sizes = Map.of("a", 1);

        private final String name = "holder";

        private final List<String> streamed = Stream.of("a").toList();

        private final Set<String> collected = Stream.of("a").collect(Collectors.toUnmodifiableSet());

        private final Map<String, String> collectedMutably =
                Stream.of("a").collect(Collectors.toMap(Function.identity(), Function.identity()));

        private final List<String> wrapped = Collections.unmodifiableList(new ArrayList<>());

        private final List<String> grownWhenAsked;

        private final List<String> grownOtherwise;

        private final List<String> wrappedGiven;

        private final List<String> wrappedAlias;

        private final List<String> wrappedGetter;

        private final Map<String, String> wrappedFresh = Collections.unmodifiableMap(new HashMap<>());

        public Holders(List<String> given, Growth growth, Table table) {
            this.copied = List.copyOf(given);
            this.injected = given;
            this.grownWhenAsked = growth == Growth.GROWING ? new ArrayList<>() : List.of();
            this.grownOtherwise = growth == Growth.GROWING ? List.of() : new ArrayList<>();
            this.wrappedGiven = Collections.unmodifiableList(given);
            List<String> alias = given;
            this.wrappedAlias = Collections.unmodifiableList(alias);
            this.wrappedGetter = Collections.unmodifiableList(table.rules());
        }
    }

    public record Table(List<String> rules) {
    }

    public record Tag(String name) {

        private static final Map<String, Tag> INTERNED = new HashMap<>();
    }

    public enum Growth {
        GROWING,
        FIXED
    }

    public static final class Helper {

        private int attempts;

        @MutableState
        private int declaredAttempts;

        private final List<String> names = List.of("a");

        private final HashMap<String, String> cache = new HashMap<>();
    }

    public static final class Statics {

        private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

        private static final Map<String, Integer> SEEN = new HashMap<>();

        @MutableState
        private static final Set<String> DECLARED = new HashSet<>();

        private static final Set<String> NAMES = Set.of("a");

        private Statics() {
        }
    }
}
