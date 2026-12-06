package org.danteplanner.backend.architecture;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Frame;

import org.danteplanner.backend.architecture.CallSummaries.Implementation;
import org.danteplanner.backend.architecture.CallSummaries.Scope;
import org.danteplanner.backend.architecture.CallSummaries.Summary;
import org.danteplanner.backend.architecture.LibraryTypes.ArgumentUse;
import org.danteplanner.backend.architecture.LibraryTypes.Overload;
import org.danteplanner.backend.architecture.LibraryTypes.Role;
import org.danteplanner.backend.architecture.Origins.Receiver;
import org.danteplanner.backend.architecture.Origins.ReceiverOrigin;
import org.danteplanner.backend.shared.failure.Option;

import static org.danteplanner.backend.architecture.Origins.freshNews;
import static org.danteplanner.backend.architecture.Origins.isMutableValue;
import static org.danteplanner.backend.architecture.Origins.partNews;

final class EscapeFlow {

    private final CallSummaries summaries;

    private final Contents contents;

    EscapeFlow(CallSummaries summaries, Contents contents) {
        this.summaries = summaries;
        this.contents = contents;
    }

    static final class Contents {

        private static final int PLACEHOLDERS = 32;

        private final List<AbstractInsnNode> placeholders = IntStream.range(0, PLACEHOLDERS)
                .<AbstractInsnNode>mapToObj(index -> new LabelNode())
                .toList();

        private final Map<AbstractInsnNode, AbstractInsnNode> contents = new HashMap<>();

        private final Map<AbstractInsnNode, AbstractInsnNode> owners = new HashMap<>();

        AbstractInsnNode of(AbstractInsnNode owner) {
            return contents.computeIfAbsent(owner, any -> {
                AbstractInsnNode held = new LabelNode();
                owners.put(held, owner);
                return held;
            });
        }

        Set<AbstractInsnNode> of(Set<AbstractInsnNode> owners) {
            return owners.stream().map(this::of).collect(Collectors.toSet());
        }

        Option<AbstractInsnNode> existing(AbstractInsnNode owner) {
            return Option.fromNullable(contents.get(owner));
        }

        Option<AbstractInsnNode> ownerOf(AbstractInsnNode held) {
            return Option.fromNullable(owners.get(held));
        }

        Set<AbstractInsnNode> elementsOf(ReceiverOrigin container) {
            return container instanceof ReceiverOrigin.Entries entries
                    ? entries.news()
                    : of(partNews(container));
        }

        boolean isOwn(AbstractInsnNode node) {
            return !placeholders.contains(rootOf(node));
        }

        AbstractInsnNode placeholder(int group) {
            return placeholders.get(group);
        }

        Option<Integer> groupOf(AbstractInsnNode node) {
            int group = placeholders.indexOf(node);
            return group >= 0 ? new Option.Some<>(group) : new Option.None<>();
        }

        int capacity() {
            return placeholders.size();
        }

        private AbstractInsnNode rootOf(AbstractInsnNode node) {
            AbstractInsnNode current = node;
            while (owners.containsKey(current)) {
                current = owners.get(current);
            }
            return current;
        }
    }

    record LambdaUses(Set<InvokeDynamicInsnNode> runDuringTheirCall,
            Map<AbstractInsnNode, List<InvokeDynamicInsnNode>> passedAt,
            Map<InvokeDynamicInsnNode, ReceiverOrigin> elements, Set<InvokeDynamicInsnNode> merged) {
    }

    ReceiverOrigin returnable(ReceiverOrigin value, Set<AbstractInsnNode> escaped) {
        boolean ownEscaped = freshNews(value).stream()
                .anyMatch(news -> contents.isOwn(news) && escaped.contains(news));
        return ownEscaped ? new ReceiverOrigin.Shared(1) : value;
    }

    static Set<AbstractInsnNode> escapedWhereRun(InvokeDynamicInsnNode site, Set<AbstractInsnNode> atCreation,
            LambdaUses lambdas, MethodNode method, List<Set<AbstractInsnNode>> escapedBefore) {
        Set<AbstractInsnNode> escaped = new HashSet<>(atCreation);
        lambdas.passedAt().forEach((runner, passed) -> {
            if (passed.contains(site)) {
                escaped.addAll(escapedBefore.get(method.instructions.indexOf(runner)));
            }
        });
        return escaped;
    }

    Option<ReceiverOrigin> elementOf(MethodInsnNode call, Frame<ReceiverOrigin> frame) {
        if (call.getOpcode() == Opcodes.INVOKESTATIC) {
            return new Option.None<>();
        }
        ReceiverOrigin receiver = frame.getStack(frame.getStackSize() - Type.getArgumentTypes(call.desc).length - 1);
        if (receiver instanceof ReceiverOrigin.StreamOf stream && LibraryTypes.runsPerElement(call.name)) {
            return new Option.Some<>(stream.element());
        }
        if (call.name.equals("forEach") && summaries.isA(call.owner, Role.ITERABLE)
                && receiver instanceof ReceiverOrigin.Lost lost) {
            return new Option.Some<>(new ReceiverOrigin.Lost(contents.of(lost.news())));
        }
        if (call.name.equals("forEach") && summaries.isA(call.owner, Role.ITERABLE) && !partNews(receiver).isEmpty()) {
            return new Option.Some<>(new ReceiverOrigin.Part(contents.elementsOf(receiver)));
        }
        return new Option.None<>();
    }

    LambdaUses lambdaUses(AbstractInsnNode[] instructions, Frame<ReceiverOrigin>[] frames,
            Set<InvokeDynamicInsnNode> merged) {
        Set<InvokeDynamicInsnNode> used = new HashSet<>();
        Set<InvokeDynamicInsnNode> disqualified = new HashSet<>(merged);
        Map<AbstractInsnNode, List<InvokeDynamicInsnNode>> passedAt = new HashMap<>();
        Map<InvokeDynamicInsnNode, ReceiverOrigin> elements = new HashMap<>();
        for (int index = 0; index < instructions.length; index++) {
            AbstractInsnNode instruction = instructions[index];
            Frame<ReceiverOrigin> frame = frames[index];
            if (frame == null) {
                continue;
            }
            List<ReceiverOrigin> runDuring = List.of();
            List<ReceiverOrigin> otherwise = List.of();
            Option<ReceiverOrigin> element = new Option.None<>();
            if (instruction instanceof MethodInsnNode call) {
                int arguments = Type.getArgumentTypes(call.desc).length;
                List<ReceiverOrigin> passed = stackTop(frame, arguments);
                if (summaries.runsLambdas(call.owner)) {
                    runDuring = passed;
                    element = elementOf(call, frame);
                } else {
                    otherwise = passed;
                }
                if (call.getOpcode() != Opcodes.INVOKESTATIC) {
                    otherwise = new ArrayList<>(otherwise);
                    otherwise.add(frame.getStack(frame.getStackSize() - arguments - 1));
                }
            } else if (instruction instanceof InvokeDynamicInsnNode dynamic) {
                otherwise = stackTop(frame, Type.getArgumentTypes(dynamic.desc).length);
            } else if (releasesTop(instruction.getOpcode())) {
                otherwise = List.of(frame.getStack(frame.getStackSize() - 1));
            }
            for (ReceiverOrigin value : runDuring) {
                if (value instanceof ReceiverOrigin.Lambda lambda) {
                    used.add(lambda.site());
                    passedAt.computeIfAbsent(instruction, call -> new ArrayList<>()).add(lambda.site());
                    element.ifSome(origin -> elements.merge(lambda.site(), origin,
                            (first, second) -> first.equals(second) ? first : new ReceiverOrigin.Shared(1)));
                }
            }
            for (ReceiverOrigin value : otherwise) {
                if (value instanceof ReceiverOrigin.Lambda lambda) {
                    disqualified.add(lambda.site());
                }
            }
        }
        used.removeAll(disqualified);
        Map<AbstractInsnNode, List<InvokeDynamicInsnNode>> qualifyingPasses = new HashMap<>();
        passedAt.forEach((call, sites) -> qualifyingPasses.put(call,
                sites.stream().filter(used::contains).toList()));
        elements.keySet().retainAll(used);
        return new LambdaUses(Set.copyOf(used), qualifyingPasses, Map.copyOf(elements), Set.copyOf(merged));
    }

    static Set<InvokeDynamicInsnNode> referencesOnAFreshSupply(AbstractInsnNode[] instructions,
            Frame<ReceiverOrigin>[] frames, Set<InvokeDynamicInsnNode> merged) {
        Set<InvokeDynamicInsnNode> references = new HashSet<>();
        Set<InvokeDynamicInsnNode> disqualified = new HashSet<>(merged);
        for (int index = 0; index < instructions.length; index++) {
            Frame<ReceiverOrigin> frame = frames[index];
            if (frame == null) {
                continue;
            }
            List<ReceiverOrigin> consumed = consumedOperands(instructions[index], frame);
            int accumulatorsFrom = consumed.size() - 2;
            boolean freshSupply = isThreeArgumentCollect(instructions[index])
                    && consumed.get(consumed.size() - 3) instanceof ReceiverOrigin.ConstructorReference;
            for (int position = 0; position < consumed.size(); position++) {
                if (consumed.get(position) instanceof ReceiverOrigin.MethodReference reference) {
                    (freshSupply && position >= accumulatorsFrom ? references : disqualified).add(reference.site());
                }
            }
        }
        references.removeAll(disqualified);
        return references;
    }

    private static boolean isThreeArgumentCollect(AbstractInsnNode instruction) {
        return instruction instanceof MethodInsnNode call && LibraryTypes.collectsWithASupplier(Overload.of(call));
    }

    static List<ReceiverOrigin> consumedOperands(AbstractInsnNode instruction, Frame<ReceiverOrigin> frame) {
        if (instruction instanceof MethodInsnNode call) {
            int operands = Type.getArgumentTypes(call.desc).length
                    + (call.getOpcode() == Opcodes.INVOKESTATIC ? 0 : 1);
            return stackTop(frame, operands);
        }
        if (instruction instanceof InvokeDynamicInsnNode dynamic) {
            return stackTop(frame, Type.getArgumentTypes(dynamic.desc).length);
        }
        if (releasesTop(instruction.getOpcode())) {
            return List.of(frame.getStack(frame.getStackSize() - 1));
        }
        return List.of();
    }

    private static boolean releasesTop(int opcode) {
        return opcode == Opcodes.PUTFIELD || opcode == Opcodes.PUTSTATIC || opcode == Opcodes.ARETURN
                || opcode == Opcodes.ATHROW || isArrayStore(opcode);
    }

    static Set<AbstractInsnNode> allocations(Frame<ReceiverOrigin>[] frames) {
        Set<AbstractInsnNode> allocations = new HashSet<>();
        for (Frame<ReceiverOrigin> frame : frames) {
            if (frame != null) {
                slots(frame).forEach(value -> allocations.addAll(freshNews(value)));
            }
        }
        return allocations;
    }

    private static Stream<ReceiverOrigin> slots(Frame<ReceiverOrigin> frame) {
        return Stream.concat(IntStream.range(0, frame.getLocals()).mapToObj(frame::getLocal),
                IntStream.range(0, frame.getStackSize()).mapToObj(frame::getStack));
    }

    List<Set<AbstractInsnNode>> escapedBefore(AbstractInsnNode[] instructions, Frame<ReceiverOrigin>[] frames,
            List<Set<Integer>> successors, List<Set<AbstractInsnNode>> letGo, Set<AbstractInsnNode> allocations,
            Set<AbstractInsnNode> escapedOnEntry, Map<AbstractInsnNode, Set<AbstractInsnNode>> holds) {
        List<Set<AbstractInsnNode>> before = new ArrayList<>(Collections.nCopies(instructions.length, null));
        Deque<Integer> pending = new ArrayDeque<>();
        before.set(0, closed(new HashSet<>(escapedOnEntry), holds));
        pending.push(0);
        while (!pending.isEmpty()) {
            int index = pending.pop();
            Set<AbstractInsnNode> after = new HashSet<>(before.get(index));
            AbstractInsnNode instruction = instructions[index];
            if (allocations.contains(instruction) && frames[index] != null && slots(frames[index])
                    .noneMatch(value -> freshNews(value).contains(instruction))) {
                after.remove(instruction);
            }
            after.addAll(letGo.get(index));
            closed(after, holds);
            for (int successor : successors.get(index)) {
                Set<AbstractInsnNode> known = before.get(successor);
                if (known == null) {
                    before.set(successor, new HashSet<>(after));
                    pending.push(successor);
                } else if (known.addAll(after)) {
                    pending.push(successor);
                }
            }
        }
        return before.stream().map(escaped -> escaped == null ? Set.<AbstractInsnNode>of() : escaped).toList();
    }

    private Set<AbstractInsnNode> closed(Set<AbstractInsnNode> escaped,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds) {
        Deque<AbstractInsnNode> pending = new ArrayDeque<>(escaped);
        while (!pending.isEmpty()) {
            AbstractInsnNode next = pending.pop();
            Set<AbstractInsnNode> reached = new HashSet<>(holds.getOrDefault(next, Set.of()));
            contents.existing(next).ifSome(reached::add);
            for (AbstractInsnNode held : reached) {
                if (escaped.add(held)) {
                    pending.push(held);
                }
            }
        }
        return escaped;
    }

    Set<AbstractInsnNode> letGoAt(AbstractInsnNode instruction, Frame<ReceiverOrigin> frame, LambdaUses lambdas,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> letGoByBody,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds, Scope scope) {
        if (instruction.getOpcode() == Opcodes.AASTORE) {
            Set<AbstractInsnNode> array = partNews(frame.getStack(frame.getStackSize() - 3));
            ReceiverOrigin value = frame.getStack(frame.getStackSize() - 1);
            if (!array.isEmpty()) {
                return keep(contents.of(array), freshNews(value), isMutableValue(value), holds);
            }
            return freshNews(value);
        }
        if (instruction.getOpcode() == Opcodes.PUTFIELD) {
            Set<AbstractInsnNode> holder = partNews(frame.getStack(frame.getStackSize() - 2));
            Set<AbstractInsnNode> value = freshNews(frame.getStack(frame.getStackSize() - 1));
            if (holder.isEmpty()) {
                return value;
            }
            return keep(contents.of(holder), value, holdsParts(Type.getType(((FieldInsnNode) instruction).desc))
                    && isMutableValue(frame.getStack(frame.getStackSize() - 1)), holds);
        }
        if (instruction instanceof MethodInsnNode call) {
            List<ReceiverOrigin> operands = consumedOperands(call, frame);
            Option<Summary> summary = summaries.resolve(call)
                    .map(callee -> summaries.summarize(callee, operands, call, scope));
            if (summary instanceof Option.None<Summary> && call.getOpcode() != Opcodes.INVOKESTATIC
                    && operands.getFirst() instanceof ReceiverOrigin.SeededLambda) {
                summary = summaries.summarizeImplementation(operands.getFirst(), operands.subList(1, operands.size()),
                        call, scope);
            }
            if (summary instanceof Option.Some<Summary>(Summary found)) {
                found.holds().forEach((holder, held) ->
                        holds.computeIfAbsent(holder, any -> new HashSet<>()).addAll(held));
                return found.letGo();
            }
        }
        Set<AbstractInsnNode> kept = new HashSet<>();
        if (instruction instanceof MethodInsnNode call) {
            kept.addAll(stores(call, frame, holds, scope));
        }
        Set<AbstractInsnNode> news = escapingValues(instruction, frame, lambdas).stream()
                .flatMap(value -> freshNews(value).stream())
                .collect(Collectors.toSet());
        news.addAll(kept);
        lambdas.passedAt().getOrDefault(instruction, List.of())
                .forEach(site -> news.addAll(letGoByBody.getOrDefault(site, Set.of())));
        if (instruction instanceof MethodInsnNode call && summaries.runsLambdas(call.owner)) {
            ReceiverOrigin element = elementOf(call, frame).fold(found -> found, () -> new ReceiverOrigin.Shared(1));
            for (ReceiverOrigin argument : stackTop(frame, Type.getArgumentTypes(call.desc).length)) {
                if (argument instanceof ReceiverOrigin.SeededLambda) {
                    news.addAll(summaries.summarizeImplementation(argument, List.of(element), call, scope)
                            .fold(Summary::letGo, () -> freshNews(argument)));
                }
            }
        }
        return news;
    }

    private List<ReceiverOrigin> escapingValues(AbstractInsnNode instruction, Frame<ReceiverOrigin> frame,
            LambdaUses lambdas) {
        int top = frame.getStackSize() - 1;
        int opcode = instruction.getOpcode();
        if (opcode == Opcodes.PUTSTATIC || (isArrayStore(opcode) && opcode != Opcodes.AASTORE)) {
            return List.of(frame.getStack(top));
        }
        if (opcode == Opcodes.ARETURN && summaries.implementationOf(frame.getStack(top)) instanceof Option.Some) {
            return List.of(frame.getStack(top));
        }
        if (instruction instanceof MethodInsnNode call) {
            Overload overload = Overload.of(call);
            if (LibraryTypes.returnsItsArgument(overload) || LibraryTypes.backsOntoItsArgument(overload)
                    || LibraryTypes.streamsASpliterator(overload) || storesIntoOwnContainer(call, frame)) {
                return List.of();
            }
            List<ReceiverOrigin> arguments = stackTop(frame, Type.getArgumentTypes(call.desc).length);
            Option<Integer> target = call.getOpcode() == Opcodes.INVOKESTATIC
                    ? LibraryTypes.writtenArgument(overload)
                    : new Option.None<>();
            if (target.fold(index -> index < arguments.size() && !partNews(arguments.get(index)).isEmpty(),
                    () -> false)) {
                return List.of();
            }
            boolean runner = summaries.runsLambdas(call.owner);
            return IntStream.range(0, arguments.size())
                    .filter(index -> target.fold(written -> written != index, () -> true) && !isBorrowed(call, index))
                    .mapToObj(arguments::get)
                    .filter(argument -> !runner || !(argument instanceof ReceiverOrigin.Lambda
                            || argument instanceof ReceiverOrigin.SeededLambda))
                    .toList();
        }
        if (instruction instanceof InvokeDynamicInsnNode dynamic && lambdas.merged().contains(dynamic)) {
            return stackTop(frame, Type.getArgumentTypes(dynamic.desc).length);
        }
        return List.of();
    }

    static Set<AbstractInsnNode> keep(Set<AbstractInsnNode> held, Set<AbstractInsnNode> stored, boolean mutable,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds) {
        if (stored.isEmpty()) {
            return mutable ? held : Set.of();
        }
        held.forEach(node -> holds.computeIfAbsent(node, any -> new HashSet<>()).addAll(stored));
        stored.forEach(node -> holds.computeIfAbsent(node, any -> new HashSet<>()).addAll(held));
        return Set.of();
    }

    private boolean holdsParts(Type type) {
        return (type.getSort() == Type.OBJECT || type.getSort() == Type.ARRAY)
                && LibraryTypes.holdsParts(type.getClassName(), summaries.lineage(internalName(type)));
    }

    private static String internalName(Type type) {
        return type.getSort() == Type.OBJECT || type.getSort() == Type.ARRAY ? type.getInternalName() : "";
    }

    private boolean storesIntoOwnContainer(MethodInsnNode call, Frame<ReceiverOrigin> frame) {
        return !storeHolder(call, frame).isEmpty();
    }

    private Set<AbstractInsnNode> storeHolder(MethodInsnNode call, Frame<ReceiverOrigin> frame) {
        if (call.getOpcode() == Opcodes.INVOKESTATIC || CallSummaries.isProject(call.owner)) {
            return Set.of();
        }
        ReceiverOrigin receiver = consumedOperands(call, frame).getFirst();
        if (receiver instanceof ReceiverOrigin.Cursor cursor) {
            return summaries.isA(call.owner, Role.ITERATOR) && isStore(call) ? partNews(cursor.backing()) : Set.of();
        }
        return summaries.isA(call.owner, Role.STORE) ? partNews(receiver) : Set.of();
    }

    private boolean isStore(MethodInsnNode call) {
        return !LibraryTypes.isReader(call.name, summaries.lineage(call.owner))
                && !LibraryTypes.isCursorMove(call.name);
    }

    private Set<AbstractInsnNode> stores(MethodInsnNode call, Frame<ReceiverOrigin> frame,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds, Scope scope) {
        if (CallSummaries.isProject(call.owner)) {
            return Set.of();
        }
        Type[] types = Type.getArgumentTypes(call.desc);
        List<ReceiverOrigin> arguments = stackTop(frame, types.length);
        if (call.getOpcode() == Opcodes.INVOKESTATIC) {
            return LibraryTypes.writtenArgument(Overload.of(call))
                    .filter(target -> target < arguments.size())
                    .fold(target -> storeInto(arguments.get(target), call, types, arguments,
                            new Option.Some<>(target), true, holds, scope), () -> Set.of());
        }
        ReceiverOrigin receiver = consumedOperands(call, frame).getFirst();
        boolean cursor = receiver instanceof ReceiverOrigin.Cursor;
        ReceiverOrigin holder = receiver instanceof ReceiverOrigin.Cursor iterator ? iterator.backing() : receiver;
        boolean storeType = cursor ? summaries.isA(call.owner, Role.ITERATOR) : summaries.isA(call.owner, Role.STORE);
        if (!storeType || !isStore(call)) {
            return Set.of();
        }
        return storeInto(holder, call, types, arguments, new Option.None<>(), LibraryTypes.copiesArguments(call.name),
                holds, scope);
    }

    private Set<AbstractInsnNode> storeInto(ReceiverOrigin holder, MethodInsnNode call, Type[] types,
            List<ReceiverOrigin> arguments, Option<Integer> skipped, boolean copying,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds, Scope scope) {
        if (holder instanceof ReceiverOrigin.Lost lost) {
            return lost.news();
        }
        if (partNews(holder).isEmpty()) {
            return Set.of();
        }
        Set<AbstractInsnNode> held = contents.of(partNews(holder));
        Set<AbstractInsnNode> letGo = new HashSet<>();
        for (int index = 0; index < types.length; index++) {
            ReceiverOrigin argument = arguments.get(index);
            int sort = types[index].getSort();
            int position = index;
            if (skipped.fold(target -> target == position, () -> false)
                    || (sort != Type.OBJECT && sort != Type.ARRAY) || !isMutableValue(argument)) {
                continue;
            }
            if (summaries.implementationOf(argument) instanceof Option.Some
                    || (argument instanceof ReceiverOrigin.Shared && isFunctional(types[index]))) {
                letGo.addAll(storeResult(held, argument, call, holds, scope));
                continue;
            }
            if (partNews(argument).isEmpty()) {
                letGo.addAll(held);
                letGo.addAll(freshNews(argument));
                continue;
            }
            boolean copies = copying && (sort == Type.ARRAY || summaries.isA(internalName(types[index]), Role.PART));
            letGo.addAll(keep(held, copies ? contents.of(partNews(argument)) : partNews(argument), true, holds));
        }
        return letGo;
    }

    private Set<AbstractInsnNode> storeResult(Set<AbstractInsnNode> held, ReceiverOrigin function,
            MethodInsnNode call, Map<AbstractInsnNode, Set<AbstractInsnNode>> holds, Scope scope) {
        if (!(summaries.implementationOf(function) instanceof Option.Some<Implementation>(Implementation found))) {
            return held;
        }
        MethodNode method = found.callee().method();
        Type returned = Type.getReturnType(method.desc);
        if (returned.getSort() != Type.OBJECT && returned.getSort() != Type.ARRAY) {
            return Set.of();
        }
        int parameters = Type.getArgumentTypes(method.desc).length + ((method.access & Opcodes.ACC_STATIC) == 0 ? 1 : 0)
                - found.captured().size();
        List<ReceiverOrigin> inputs = Collections.nCopies(Math.max(parameters, 0), new ReceiverOrigin.Shared(1));
        Option<ReceiverOrigin> result = CallSummaries.invocation(found, inputs)
                .map(operands -> summaries.summarize(found.callee(), operands, call, scope).returned());
        if (!(result instanceof Option.Some<ReceiverOrigin>(ReceiverOrigin value))) {
            return held;
        }
        if (!isMutableValue(value)) {
            return Set.of();
        }
        boolean owned = value instanceof ReceiverOrigin.Fresh
                || (value instanceof ReceiverOrigin.Part part && held.containsAll(part.news()));
        if (!owned) {
            return held;
        }
        return keep(held, partNews(value), true, holds);
    }

    private static boolean isFunctional(Type type) {
        return type.getSort() == Type.OBJECT && type.getInternalName().startsWith("java/util/function/");
    }

    static List<ReceiverOrigin> stackTop(Frame<ReceiverOrigin> frame, int count) {
        int size = frame.getStackSize();
        return IntStream.range(size - count, size).mapToObj(frame::getStack).toList();
    }

    static List<Receiver> argumentOrigins(List<ReceiverOrigin> values, Set<AbstractInsnNode> escaped) {
        return values.stream()
                .map(value -> value instanceof ReceiverOrigin.Cursor ? Receiver.CURSOR : receiver(value, escaped))
                .toList();
    }

    static Receiver target(ReceiverOrigin value, String method, Set<AbstractInsnNode> escaped) {
        if (value instanceof ReceiverOrigin.Cursor cursor) {
            return LibraryTypes.isCursorMove(method) ? Receiver.FRESH : receiver(cursor.backing(), escaped);
        }
        return receiver(value, escaped);
    }

    static Receiver receiver(ReceiverOrigin value, Set<AbstractInsnNode> escaped) {
        Set<AbstractInsnNode> news = partNews(value);
        return !news.isEmpty() && news.stream().noneMatch(escaped::contains) ? Receiver.FRESH : Receiver.SHARED;
    }

    private boolean isBorrowed(MethodInsnNode call, int index) {
        return LibraryTypes.use(Overload.of(call), index, summaries.lineage(call.owner))
                .fold(use -> use == ArgumentUse.BORROWS, () -> false);
    }

    static boolean isArrayStore(int opcode) {
        return opcode >= Opcodes.IASTORE && opcode <= Opcodes.SASTORE;
    }
}
