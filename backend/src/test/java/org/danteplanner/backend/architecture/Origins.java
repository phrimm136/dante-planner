package org.danteplanner.backend.architecture;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.analysis.Value;

final class Origins {

    enum Receiver {
        FRESH, SHARED, NONE, CURSOR;

        private Receiver and(Receiver other) {
            return this == other ? this : SHARED;
        }
    }

    sealed interface ReceiverOrigin extends Value {

        @Override
        default int getSize() {
            return 1;
        }

        record Fresh(Set<AbstractInsnNode> news) implements ReceiverOrigin {
        }

        record Shared(int size) implements ReceiverOrigin {

            @Override
            public int getSize() {
                return size;
            }
        }

        record Lambda(InvokeDynamicInsnNode site, List<ReceiverOrigin> captured) implements ReceiverOrigin {
        }

        record ConstructorReference() implements ReceiverOrigin {
        }

        record FreshCollector() implements ReceiverOrigin {
        }

        record MethodReference(InvokeDynamicInsnNode site, List<ReceiverOrigin> captured) implements ReceiverOrigin {
        }

        record Cursor(ReceiverOrigin backing) implements ReceiverOrigin {
        }

        record Part(Set<AbstractInsnNode> news) implements ReceiverOrigin {
        }

        record StreamOf(ReceiverOrigin element) implements ReceiverOrigin {
        }

        record SeededLambda(String owner, String key, int tag, List<ReceiverOrigin> captured)
                implements ReceiverOrigin {
        }

        record Nothing() implements ReceiverOrigin {
        }

        record Entries(Set<AbstractInsnNode> news) implements ReceiverOrigin {
        }

        record Lost(Set<AbstractInsnNode> news) implements ReceiverOrigin {
        }

        record Constant() implements ReceiverOrigin {
        }
    }

    sealed interface SeedSlot {

        record SharedSlot() implements SeedSlot {
        }

        record Group(int index) implements SeedSlot {
        }

        record LambdaSlot(String owner, String key, int tag, List<SeedSlot> captured) implements SeedSlot {
        }
    }

    record CallSite(String owner, String name, String parameters, int line) {
    }

    record ArraySite(int line) {
    }

    record Operands(Receiver receiver, List<Receiver> arguments, List<SeedSlot> seed) {

        Operands and(Operands other) {
            List<SeedSlot> seeds = seed.equals(other.seed) ? seed : List.of();
            if (arguments.size() != other.arguments.size()) {
                int size = Math.max(arguments.size(), other.arguments.size());
                return new Operands(receiver.and(other.receiver), Collections.nCopies(size, Receiver.SHARED), seeds);
            }
            List<Receiver> both = IntStream.range(0, arguments.size())
                    .mapToObj(index -> arguments.get(index).and(other.arguments.get(index)))
                    .toList();
            return new Operands(receiver.and(other.receiver), both, seeds);
        }
    }

    private Origins() {
    }

    static Set<AbstractInsnNode> partNews(ReceiverOrigin value) {
        return switch (value) {
            case ReceiverOrigin.Fresh fresh -> fresh.news();
            case ReceiverOrigin.Part part -> part.news();
            case ReceiverOrigin.Entries entries -> entries.news();
            default -> Set.of();
        };
    }

    static boolean isMutableValue(ReceiverOrigin value) {
        return !(value instanceof ReceiverOrigin.Constant || value instanceof ReceiverOrigin.Nothing);
    }

    static Set<AbstractInsnNode> freshNews(ReceiverOrigin value) {
        return switch (value) {
            case ReceiverOrigin.Fresh fresh -> fresh.news();
            case ReceiverOrigin.Part part -> part.news();
            case ReceiverOrigin.Entries entries -> entries.news();
            case ReceiverOrigin.Lost lost -> lost.news();
            case ReceiverOrigin.Cursor cursor -> freshNews(cursor.backing());
            case ReceiverOrigin.StreamOf stream -> freshNews(stream.element());
            case ReceiverOrigin.Lambda lambda -> capturedNews(lambda.captured());
            case ReceiverOrigin.MethodReference reference -> capturedNews(reference.captured());
            case ReceiverOrigin.SeededLambda seeded -> capturedNews(seeded.captured());
            default -> Set.of();
        };
    }

    private static Set<AbstractInsnNode> capturedNews(List<ReceiverOrigin> captured) {
        return captured.stream().flatMap(value -> freshNews(value).stream()).collect(Collectors.toSet());
    }

    record Merged(ReceiverOrigin value, Set<InvokeDynamicInsnNode> mergedSites) {
    }

    static ReceiverOrigin merge(ReceiverOrigin value1, ReceiverOrigin value2) {
        return merged(value1, value2).value();
    }

    static Merged merged(ReceiverOrigin value1, ReceiverOrigin value2) {
        if (value1.equals(value2) || value2 instanceof ReceiverOrigin.Nothing) {
            return new Merged(value1, Set.of());
        }
        if (value1 instanceof ReceiverOrigin.Nothing) {
            return new Merged(value2, Set.of());
        }
        if (value1 instanceof ReceiverOrigin.Fresh first && value2 instanceof ReceiverOrigin.Fresh second) {
            return new Merged(new ReceiverOrigin.Fresh(union(first.news(), second.news())), Set.of());
        }
        if (value1 instanceof ReceiverOrigin.Entries first && value2 instanceof ReceiverOrigin.Entries second) {
            return new Merged(new ReceiverOrigin.Entries(union(first.news(), second.news())), Set.of());
        }
        if (value1 instanceof ReceiverOrigin.Cursor first && value2 instanceof ReceiverOrigin.Cursor second) {
            Merged backing = merged(first.backing(), second.backing());
            return new Merged(new ReceiverOrigin.Cursor(backing.value()), backing.mergedSites());
        }
        boolean entries = value1 instanceof ReceiverOrigin.Entries || value2 instanceof ReceiverOrigin.Entries;
        if (!entries && !partNews(value1).isEmpty() && !partNews(value2).isEmpty()) {
            return new Merged(new ReceiverOrigin.Part(union(partNews(value1), partNews(value2))), Set.of());
        }
        if (value1 instanceof ReceiverOrigin.StreamOf first && value2 instanceof ReceiverOrigin.StreamOf second) {
            Merged element = merged(first.element(), second.element());
            return new Merged(new ReceiverOrigin.StreamOf(element.value()), element.mergedSites());
        }
        Set<InvokeDynamicInsnNode> sites = Stream.of(value1, value2)
                .flatMap(value -> switch (value) {
                    case ReceiverOrigin.Lambda lambda -> Stream.of(lambda.site());
                    case ReceiverOrigin.MethodReference reference -> Stream.of(reference.site());
                    default -> Stream.empty();
                })
                .collect(Collectors.toUnmodifiableSet());
        Set<AbstractInsnNode> lost = union(freshNews(value1), freshNews(value2));
        if (!lost.isEmpty()) {
            return new Merged(new ReceiverOrigin.Lost(lost), sites);
        }
        return new Merged(new ReceiverOrigin.Shared(value1.getSize() == value2.getSize() ? value1.getSize() : 1), sites);
    }

    private static Set<AbstractInsnNode> union(Set<AbstractInsnNode> first, Set<AbstractInsnNode> second) {
        Set<AbstractInsnNode> both = new HashSet<>(first);
        both.addAll(second);
        return Set.copyOf(both);
    }
}
