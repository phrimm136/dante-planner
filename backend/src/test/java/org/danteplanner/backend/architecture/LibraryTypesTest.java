package org.danteplanner.backend.architecture;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.architecture.LibraryTypes.ArgumentSite;
import org.danteplanner.backend.architecture.LibraryTypes.Overload;
import org.danteplanner.backend.shared.failure.Option;

import static org.assertj.core.api.Assertions.assertThat;

class LibraryTypesTest {

    private static final Map<String, Class<?>> PRIMITIVES = Map.of(
            "boolean", boolean.class, "byte", byte.class, "char", char.class, "short", short.class,
            "int", int.class, "long", long.class, "float", float.class, "double", double.class);

    @Test
    void listedTypes_WhenLoaded_ResolveOnTheTestClasspath() {
        Stream<String> listed = LibraryTypes.listings().stream().flatMap(listing -> listing.types().stream());
        Stream<String> owners = LibraryTypes.listedOverloads().stream().map(Overload::owner);

        assertThat(Stream.concat(listed, owners).distinct().filter(name -> load(name) instanceof Option.None))
                .isEmpty();
    }

    @Test
    void listedMembers_WhenLookedUpByReflection_ExistOnOneOfTheirTypesOrItsSupertypes() {
        assertThat(LibraryTypes.listings().stream()
                .flatMap(listing -> listing.members().stream()
                        .filter(member -> listing.types().stream().noneMatch(type -> declares(type, member)))
                        .map(member -> listing.types() + " " + member)))
                .isEmpty();
    }

    @Test
    void listedOverloads_WhenLookedUpByReflection_ExistWithTheirParameters() {
        assertThat(LibraryTypes.listedOverloads().stream().filter(overload -> !exists(overload)))
                .isEmpty();
    }

    @Test
    void argumentSites_WhenComparedWithTheirOverload_PointInsideTheParameters() {
        assertThat(LibraryTypes.argumentSites().stream()
                .filter(site -> site.position() >= site.overload().parameters().size())
                .map(ArgumentSite::overload))
                .isEmpty();
    }

    private static Option<Class<?>> load(String name) {
        if (PRIMITIVES.containsKey(name)) {
            return new Option.Some<>(PRIMITIVES.get(name));
        }
        if (name.endsWith("[]")) {
            return load(name.substring(0, name.length() - 2)).map(Class::arrayType);
        }
        try {
            return new Option.Some<>(Class.forName(name, false, LibraryTypesTest.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError e) {
            return new Option.None<>();
        }
    }

    private static boolean declares(String type, String member) {
        return load(type).fold(found -> members(found).anyMatch(unit -> nameOf(unit).equals(member)), () -> false);
    }

    private static boolean exists(Overload overload) {
        List<Option<Class<?>>> parameters = overload.parameters().stream().map(LibraryTypesTest::load).toList();
        if (parameters.stream().anyMatch(Option.None.class::isInstance)) {
            return false;
        }
        List<Class<?>> types = parameters.stream().flatMap(Option::stream).toList();
        return load(overload.owner()).fold(owner -> members(owner)
                .anyMatch(unit -> nameOf(unit).equals(overload.name())
                        && Arrays.asList(unit.getParameterTypes()).equals(types)), () -> false);
    }

    private static Stream<Executable> members(Class<?> type) {
        Stream<Executable> constructors = Arrays.stream(type.getDeclaredConstructors());
        return Stream.concat(constructors, lineage(type).stream()
                .flatMap(supertype -> Arrays.stream(supertype.getDeclaredMethods())));
    }

    private static String nameOf(Executable unit) {
        return unit instanceof Constructor<?> ? LibraryTypes.CONSTRUCTOR : unit.getName();
    }

    private static Set<Class<?>> lineage(Class<?> type) {
        Set<Class<?>> lineage = new LinkedHashSet<>();
        Deque<Class<?>> pending = new ArrayDeque<>(List.of(type));
        while (!pending.isEmpty()) {
            Class<?> next = pending.pop();
            if (lineage.add(next)) {
                Option.fromNullable(next.getSuperclass()).ifSome(pending::push);
                pending.addAll(List.of(next.getInterfaces()));
            }
        }
        lineage.add(Object.class);
        return lineage;
    }
}
