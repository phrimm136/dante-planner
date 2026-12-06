package org.danteplanner.backend.architecture;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;

import org.danteplanner.backend.architecture.EscapeFlow.Contents;
import org.danteplanner.backend.architecture.EscapeFlow.LambdaUses;
import org.danteplanner.backend.architecture.LibraryTypes.Lineage;
import org.danteplanner.backend.architecture.LibraryTypes.Role;
import org.danteplanner.backend.architecture.Origins.ArraySite;
import org.danteplanner.backend.architecture.Origins.CallSite;
import org.danteplanner.backend.architecture.Origins.Operands;
import org.danteplanner.backend.architecture.Origins.Receiver;
import org.danteplanner.backend.architecture.Origins.ReceiverOrigin;
import org.danteplanner.backend.architecture.Origins.SeedSlot;
import org.danteplanner.backend.shared.failure.Option;

import static org.danteplanner.backend.architecture.EscapeFlow.argumentOrigins;
import static org.danteplanner.backend.architecture.EscapeFlow.consumedOperands;
import static org.danteplanner.backend.architecture.EscapeFlow.isArrayStore;
import static org.danteplanner.backend.architecture.EscapeFlow.receiver;
import static org.danteplanner.backend.architecture.EscapeFlow.stackTop;
import static org.danteplanner.backend.architecture.Origins.freshNews;
import static org.danteplanner.backend.architecture.Origins.partNews;

final class CallSummaries {

    private static final int RECURSION_ROUNDS = 4;

    private static final String PROJECT = "org/danteplanner/";

    private static final String LAMBDA_PREFIX = "lambda$";

    private static final Set<Integer> INSTANCE_HANDLES = Set.of(
            Opcodes.H_INVOKEVIRTUAL, Opcodes.H_INVOKEINTERFACE, Opcodes.H_INVOKESPECIAL);

    private static final Analysis OPTIMISTIC = new Analysis(Map.of(), Set.of(), Set.of(),
            new ReceiverOrigin.Shared(1), Map.of(), Map.of());

    private final Map<String, Option<ClassMethods>> byClass = new HashMap<>();

    private final Map<String, Analysis> analyses = new HashMap<>();

    private final Map<String, Option<Class<?>>> classes = new HashMap<>();

    private final Contents contents = new Contents();

    private final EscapeFlow escape = new EscapeFlow(this, contents);

    record ClassMethods(String owner, boolean isFinal, Map<String, MethodNode> methods) {
    }

    record Callee(ClassMethods owner, MethodNode method) {

        private String key() {
            return method.name + method.desc;
        }
    }

    record Implementation(Callee callee, int tag, List<ReceiverOrigin> captured) {
    }

    private record Seeds(List<SeedSlot> slots, List<Set<AbstractInsnNode>> groups) {
    }

    record Summary(Set<AbstractInsnNode> letGo, ReceiverOrigin returned,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds, Map<String, List<List<ReceiverOrigin>>> invocations) {
    }

    record Analysis(Map<CallSite, Operands> calls, Set<ArraySite> sharedArrayStores,
            Set<AbstractInsnNode> letGo, ReceiverOrigin returned, Map<AbstractInsnNode, Set<AbstractInsnNode>> holds,
            Map<String, List<List<ReceiverOrigin>>> invocations) {
    }

    private record Invocation(int index, List<ReceiverOrigin> operands) {
    }

    static final class Scope {

        private final Map<String, Analysis> assumptions;

        private final Option<Scope> parent;

        private final Option<String> assumed;

        private final Set<String> consulted = new HashSet<>();

        private Scope(Map<String, Analysis> assumptions, Option<Scope> parent, Option<String> assumed) {
            this.assumptions = assumptions;
            this.parent = parent;
            this.assumed = assumed;
        }

        private static Scope root() {
            return new Scope(Map.of(), new Option.None<>(), new Option.None<>());
        }

        private Scope assuming(String id, Analysis assumption) {
            Map<String, Analysis> deeper = new HashMap<>(assumptions);
            deeper.put(id, assumption);
            return new Scope(Map.copyOf(deeper), new Option.Some<>(this), new Option.Some<>(id));
        }

        private Option<Analysis> assumption(String id) {
            return Option.fromNullable(assumptions.get(id));
        }

        private Set<String> unconsultedAssumptions() {
            return assumptions.keySet().stream()
                    .filter(id -> !consultedSince(id))
                    .collect(Collectors.toSet());
        }

        private boolean consultedSince(String id) {
            if (consulted.contains(id)) {
                return true;
            }
            if (assumed.fold(id::equals, () -> false)) {
                return false;
            }
            return parent.fold(outer -> outer.consultedSince(id), () -> false);
        }

        private void record(Set<String> ids) {
            consulted.addAll(ids);
        }
    }

    Option<Analysis> analysisOf(String className, String key, List<SeedSlot> seed) {
        return classMethods(className)
                .filter(methods -> methods.methods().containsKey(key))
                .map(methods -> analysisOf(methods, key, seed, Scope.root()));
    }

    boolean isA(String internalOwner, Role role) {
        return role.admits(lineage(internalOwner));
    }

    Lineage lineage(String internalOwner) {
        return type -> classNamed(internalOwner)
                .flatMap(owner -> classNamed(type).filter(supertype -> supertype.isAssignableFrom(owner)))
                .fold(supertype -> true, () -> false);
    }

    boolean runsLambdas(String internalOwner) {
        return LibraryTypes.runsLambdas(internalOwner.replace('/', '.'), lineage(internalOwner));
    }

    static boolean isProject(String internalOwner) {
        return internalOwner.startsWith(PROJECT);
    }

    static boolean isOwnLambda(Handle target, String owner) {
        return target.getOwner().equals(owner) && target.getName().startsWith(LAMBDA_PREFIX);
    }

    private Option<Class<?>> classNamed(String name) {
        String binaryName = name.replace('/', '.');
        if (!classes.containsKey(binaryName)) {
            classes.put(binaryName, load(binaryName));
        }
        return classes.get(binaryName);
    }

    private static Option<Class<?>> load(String binaryName) {
        try {
            return new Option.Some<>(Class.forName(binaryName, false, CallSummaries.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError e) {
            return new Option.None<>();
        }
    }

    private Option<ClassMethods> classMethods(String className) {
        return byClass.computeIfAbsent(className, CallSummaries::read);
    }

    private static Option<ClassMethods> read(String className) {
        String resource = className.replace('.', '/') + ".class";
        ClassNode owner = new ClassNode();
        try (InputStream bytes = CallSummaries.class.getClassLoader().getResourceAsStream(resource)) {
            if (bytes == null) {
                return new Option.None<>();
            }
            new ClassReader(bytes).accept(owner, ClassReader.SKIP_FRAMES);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, MethodNode> methods = owner.methods.stream()
                .filter(method -> method.instructions.size() > 0)
                .collect(Collectors.toUnmodifiableMap(method -> method.name + method.desc, method -> method));
        return new Option.Some<>(new ClassMethods(owner.name, (owner.access & Opcodes.ACC_FINAL) != 0, methods));
    }

    private Analysis analysisOf(ClassMethods owner, String key, List<SeedSlot> seed, Scope scope) {
        String id = owner.owner() + "." + key + seed;
        if (analyses.containsKey(id)) {
            return analyses.get(id);
        }
        if (scope.assumption(id) instanceof Option.Some<Analysis>(Analysis assumed)) {
            scope.record(Set.of(id));
            return assumed;
        }
        MethodNode method = owner.methods().get(key);
        Set<String> outerUnconsulted = scope.unconsultedAssumptions();
        Analysis assumption = OPTIMISTIC;
        Analysis analysis = OPTIMISTIC;
        boolean converged = false;
        for (int round = 0; round < RECURSION_ROUNDS && !converged; round++) {
            Scope deeper = scope.assuming(id, assumption);
            analysis = analyze(owner, method, seeded(method, seed), Set.of(), deeper);
            scope.record(deeper.consulted);
            converged = !deeper.consulted.contains(id) || sameSummary(analysis, assumption);
            assumption = analysis;
        }
        if (!converged) {
            Analysis unseeded = seed.isEmpty() ? analysis : analysisOf(owner, key, List.of(), scope);
            Set<AbstractInsnNode> letGo = new HashSet<>(unseeded.letGo());
            letGo.addAll(placeholdersOf(contents));
            analysis = new Analysis(unseeded.calls(), unseeded.sharedArrayStores(), Set.copyOf(letGo),
                    new ReceiverOrigin.Shared(1), Map.of(), unseeded.invocations());
        }
        if (outerUnconsulted.stream().noneMatch(scope::consultedSince)) {
            analyses.putIfAbsent(id, analysis);
        }
        return analysis;
    }

    private static Set<AbstractInsnNode> placeholdersOf(Contents contents) {
        Set<AbstractInsnNode> placeholders = new HashSet<>();
        for (int group = 0; group < contents.capacity(); group++) {
            placeholders.add(contents.placeholder(group));
        }
        return placeholders;
    }

    private boolean sameSummary(Analysis first, Analysis second) {
        return placeholders(first.letGo()).equals(placeholders(second.letGo()))
                && first.returned().equals(second.returned()) && first.holds().equals(second.holds());
    }

    private Set<AbstractInsnNode> placeholders(Set<AbstractInsnNode> news) {
        return news.stream().filter(node -> !contents.isOwn(node)).collect(Collectors.toSet());
    }

    private Map<Integer, ReceiverOrigin> seeded(MethodNode method, List<SeedSlot> seed) {
        Map<Integer, ReceiverOrigin> captured = new HashMap<>();
        List<Integer> sizes = new ArrayList<>();
        if ((method.access & Opcodes.ACC_STATIC) == 0) {
            sizes.add(1);
        }
        Stream.of(Type.getArgumentTypes(method.desc)).forEach(type -> sizes.add(type.getSize()));
        int local = 0;
        for (int operand = 0; operand < sizes.size(); operand++) {
            int slot = local;
            if (operand < seed.size()) {
                valueOf(seed.get(operand)).ifSome(value -> captured.put(slot, value));
            }
            local += sizes.get(operand);
        }
        if (method.name.equals(LibraryTypes.CONSTRUCTOR) && !captured.containsKey(0)) {
            captured.put(0, new ReceiverOrigin.Fresh(Set.of(new LabelNode())));
        }
        return captured;
    }

    private Option<ReceiverOrigin> valueOf(SeedSlot slot) {
        return switch (slot) {
            case SeedSlot.SharedSlot shared -> new Option.None<>();
            case SeedSlot.Group group ->
                    new Option.Some<>(new ReceiverOrigin.Part(Set.of(contents.placeholder(group.index()))));
            case SeedSlot.LambdaSlot lambda -> new Option.Some<>(new ReceiverOrigin.SeededLambda(lambda.owner(),
                    lambda.key(), lambda.tag(), lambda.captured().stream()
                            .map(captured -> valueOf(captured).fold(value -> value, () -> new ReceiverOrigin.Shared(1)))
                            .toList()));
        };
    }

    Option<Callee> resolve(MethodInsnNode call) {
        if (!isProject(call.owner)) {
            return new Option.None<>();
        }
        return classMethods(call.owner.replace('/', '.')).flatMap(owner -> Option
                .fromNullable(owner.methods().get(call.name + call.desc))
                .filter(method -> owner.isFinal() || call.name.equals(LibraryTypes.CONSTRUCTOR)
                        || (method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL)) != 0)
                .map(method -> new Callee(owner, method)));
    }

    Option<Implementation> implementationOf(ReceiverOrigin value) {
        return switch (value) {
            case ReceiverOrigin.Lambda lambda -> implementation(lambda.site())
                    .flatMap(target -> implementationOf(target.getOwner(), target.getName() + target.getDesc(),
                            target.getTag(), lambda.captured()));
            case ReceiverOrigin.MethodReference reference -> implementation(reference.site())
                    .flatMap(target -> implementationOf(target.getOwner(), target.getName() + target.getDesc(),
                            target.getTag(), reference.captured()));
            case ReceiverOrigin.SeededLambda seeded ->
                    implementationOf(seeded.owner(), seeded.key(), seeded.tag(), seeded.captured());
            default -> new Option.None<>();
        };
    }

    private Option<Implementation> implementationOf(String owner, String key, int tag, List<ReceiverOrigin> captured) {
        if (!isProject(owner) || tag == Opcodes.H_NEWINVOKESPECIAL) {
            return new Option.None<>();
        }
        return classMethods(owner.replace('/', '.'))
                .flatMap(methods -> Option.fromNullable(methods.methods().get(key))
                        .map(method -> new Implementation(new Callee(methods, method), tag, captured)));
    }

    static Option<List<ReceiverOrigin>> invocation(Implementation found, List<ReceiverOrigin> arguments) {
        MethodNode method = found.callee().method();
        int expected = Type.getArgumentTypes(method.desc).length + ((method.access & Opcodes.ACC_STATIC) == 0 ? 1 : 0);
        List<ReceiverOrigin> operands = new ArrayList<>(found.captured());
        operands.addAll(arguments);
        return operands.size() == expected ? new Option.Some<>(operands) : new Option.None<>();
    }

    Summary summarize(Callee callee, List<ReceiverOrigin> operands, AbstractInsnNode site, Scope scope) {
        Seeds seeds = seedsOf(operands, Set.of());
        Analysis analysis = analysisOf(callee.owner(), callee.key(), seeds.slots(), scope);
        Set<AbstractInsnNode> letGo = mapNews(analysis.letGo().stream()
                .filter(node -> !contents.isOwn(node))
                .collect(Collectors.toSet()), seeds, site);
        operands.stream()
                .filter(ReceiverOrigin.Lost.class::isInstance)
                .forEach(lost -> letGo.addAll(freshNews(lost)));
        Map<AbstractInsnNode, Set<AbstractInsnNode>> holds = new HashMap<>();
        analysis.holds().forEach((holder, held) -> {
            Set<AbstractInsnNode> heldNews = mapNews(held, seeds, site);
            mapNews(Set.of(holder), seeds, site).forEach(news ->
                    holds.computeIfAbsent(news, any -> new HashSet<>()).addAll(heldNews));
        });
        Map<String, List<List<ReceiverOrigin>>> invocations = new HashMap<>();
        analysis.invocations().forEach((implementation, calls) -> invocations.put(implementation, calls.stream()
                .map(invoked -> invoked.stream().map(value -> mapValue(value, seeds, site)).toList())
                .toList()));
        return new Summary(letGo, mapValue(analysis.returned(), seeds, site), holds, invocations);
    }

    Option<Summary> summarizeImplementation(ReceiverOrigin value, List<ReceiverOrigin> arguments,
            AbstractInsnNode site, Scope scope) {
        return implementationOf(value).flatMap(found -> invocation(found, arguments)
                .map(operands -> summarize(found.callee(), operands, site, scope)));
    }

    private Set<AbstractInsnNode> mapNews(Set<AbstractInsnNode> news, Seeds seeds, AbstractInsnNode site) {
        Set<AbstractInsnNode> mapped = new HashSet<>();
        for (AbstractInsnNode node : news) {
            mapped.addAll(mapNode(node, seeds, site));
        }
        return mapped;
    }

    private Set<AbstractInsnNode> mapNode(AbstractInsnNode node, Seeds seeds, AbstractInsnNode site) {
        return contents.ownerOf(node).fold(
                owner -> contents.of(mapNode(owner, seeds, site)),
                () -> contents.groupOf(node).fold(
                        group -> group < seeds.groups().size() ? seeds.groups().get(group) : Set.of(),
                        () -> Set.of(site)));
    }

    private ReceiverOrigin mapValue(ReceiverOrigin value, Seeds seeds, AbstractInsnNode site) {
        return switch (value) {
            case ReceiverOrigin.Fresh fresh -> {
                Set<AbstractInsnNode> mapped = mapNews(fresh.news(), seeds, site);
                yield mapped.isEmpty() ? new ReceiverOrigin.Shared(1)
                        : fresh.news().stream().anyMatch(news -> !contents.isOwn(news))
                                ? new ReceiverOrigin.Part(mapped)
                                : new ReceiverOrigin.Fresh(mapped);
            }
            case ReceiverOrigin.Part part -> {
                Set<AbstractInsnNode> mapped = mapNews(part.news(), seeds, site);
                yield mapped.isEmpty() ? new ReceiverOrigin.Shared(1) : new ReceiverOrigin.Part(mapped);
            }
            case ReceiverOrigin.StreamOf stream -> new ReceiverOrigin.StreamOf(mapValue(stream.element(), seeds, site));
            case ReceiverOrigin.Entries entries -> {
                Set<AbstractInsnNode> mapped = mapNews(entries.news(), seeds, site);
                yield mapped.isEmpty() ? new ReceiverOrigin.Shared(1) : new ReceiverOrigin.Entries(mapped);
            }
            case ReceiverOrigin.Lost lost -> {
                Set<AbstractInsnNode> mapped = mapNews(lost.news(), seeds, site);
                yield mapped.isEmpty() ? new ReceiverOrigin.Shared(1) : new ReceiverOrigin.Lost(mapped);
            }
            case ReceiverOrigin.Cursor cursor -> new ReceiverOrigin.Cursor(mapValue(cursor.backing(), seeds, site));
            case ReceiverOrigin.SeededLambda lambda -> new ReceiverOrigin.SeededLambda(lambda.owner(), lambda.key(),
                    lambda.tag(), lambda.captured().stream().map(captured -> mapValue(captured, seeds, site)).toList());
            case ReceiverOrigin.Constant constant -> constant;
            case ReceiverOrigin.Nothing nothing -> nothing;
            default -> new ReceiverOrigin.Shared(value.getSize());
        };
    }

    private Seeds seedsOf(List<ReceiverOrigin> operands, Set<AbstractInsnNode> escaped) {
        Map<Set<AbstractInsnNode>, Integer> groups = new LinkedHashMap<>();
        List<SeedSlot> slots = operands.stream().map(value -> slotOf(value, escaped, groups)).toList();
        return slots.stream().allMatch(SeedSlot.SharedSlot.class::isInstance)
                ? new Seeds(List.of(), List.of())
                : new Seeds(slots, List.copyOf(groups.keySet()));
    }

    private SeedSlot slotOf(ReceiverOrigin value, Set<AbstractInsnNode> escaped,
            Map<Set<AbstractInsnNode>, Integer> groups) {
        Set<AbstractInsnNode> news = partNews(value);
        if (!news.isEmpty()) {
            boolean fresh = news.stream().noneMatch(escaped::contains)
                    && (groups.containsKey(news) || groups.size() < contents.capacity());
            return fresh ? new SeedSlot.Group(groups.computeIfAbsent(news, key -> groups.size()))
                    : new SeedSlot.SharedSlot();
        }
        return implementationOf(value)
                .<SeedSlot>map(found -> new SeedSlot.LambdaSlot(found.callee().owner().owner(), found.callee().key(),
                        found.tag(), found.captured().stream().map(captured -> slotOf(captured, escaped, groups))
                                .toList()))
                .fold(slot -> slot, SeedSlot.SharedSlot::new);
    }

    private Analysis analyze(ClassMethods owner, MethodNode method, Map<Integer, ReceiverOrigin> captured,
            Set<AbstractInsnNode> escapedOnEntry, Scope scope) {
        OriginInterpreter interpreter = new OriginInterpreter(this, contents, owner.owner(), captured, scope);
        OriginInterpreter.EdgeRecordingAnalyzer analyzer =
                new OriginInterpreter.EdgeRecordingAnalyzer(interpreter, method.instructions.size());
        Frame<ReceiverOrigin>[] frames;
        try {
            frames = analyzer.analyze(owner.owner(), method);
        } catch (AnalyzerException e) {
            throw new IllegalStateException("cannot analyze " + owner.owner() + "." + method.name + method.desc, e);
        }
        AbstractInsnNode[] instructions = method.instructions.toArray();
        LambdaUses lambdas = escape.lambdaUses(instructions, frames, interpreter.mergedReferences());
        Set<InvokeDynamicInsnNode> onFreshReceivers = EscapeFlow.referencesOnAFreshSupply(instructions, frames,
                interpreter.mergedReferences());
        Map<AbstractInsnNode, Set<AbstractInsnNode>> letGoByBody = new HashMap<>();
        for (InvokeDynamicInsnNode site : lambdas.runDuringTheirCall()) {
            letGoByBody.put(site, body(owner, site)
                    .map(body -> analyze(owner, body, bodyContext(site, frames[method.instructions.indexOf(site)],
                            lambdas), Set.of(), scope).letGo())
                    .fold(letGo -> letGo, Set::of));
        }
        Map<AbstractInsnNode, Set<AbstractInsnNode>> holds = new HashMap<>();
        List<Set<AbstractInsnNode>> letGo = new ArrayList<>();
        for (int index = 0; index < instructions.length; index++) {
            letGo.add(frames[index] == null
                    ? Set.of()
                    : escape.letGoAt(instructions[index], frames[index], lambdas, letGoByBody, holds, scope));
        }
        List<Set<AbstractInsnNode>> escapedBefore = escape.escapedBefore(instructions, frames, analyzer.successors(),
                letGo, EscapeFlow.allocations(frames), escapedOnEntry, holds);
        Map<String, List<Invocation>> invocations = invocations(instructions, frames, scope);
        Map<CallSite, Operands> calls = new HashMap<>();
        Set<ArraySite> stores = new HashSet<>();
        List<ReceiverOrigin> returns = new ArrayList<>();
        int line = 0;
        for (int index = 0; index < instructions.length; index++) {
            AbstractInsnNode instruction = instructions[index];
            Frame<ReceiverOrigin> frame = frames[index];
            if (instruction instanceof LineNumberNode number) {
                line = number.line;
            }
            if (frame == null) {
                continue;
            }
            Set<AbstractInsnNode> escaped = escapedBefore.get(index);
            if (instruction.getOpcode() == Opcodes.ARETURN) {
                returns.add(escape.returnable(frame.getStack(frame.getStackSize() - 1), escaped));
            }
            if (instruction instanceof MethodInsnNode call) {
                int arguments = Type.getArgumentTypes(call.desc).length;
                Receiver receiver = call.getOpcode() == Opcodes.INVOKESTATIC
                        ? Receiver.NONE
                        : EscapeFlow.target(frame.getStack(frame.getStackSize() - arguments - 1), call.name, escaped);
                CallSite site = new CallSite(call.owner.replace('/', '.'), call.name, parameters(call.desc), line);
                List<SeedSlot> seed = resolve(call) instanceof Option.Some
                        ? seedsOf(consumedOperands(call, frame), escaped).slots()
                        : List.of();
                calls.merge(site, new Operands(receiver, argumentOrigins(stackTop(frame, arguments), escaped), seed),
                        Operands::and);
            } else if (instruction instanceof InvokeDynamicInsnNode dynamic
                    && implementation(dynamic) instanceof Option.Some<Handle>(Handle target)) {
                List<ReceiverOrigin> capturedValues = stackTop(frame, Type.getArgumentTypes(dynamic.desc).length);
                Receiver receiver = !INSTANCE_HANDLES.contains(target.getTag())
                        ? Receiver.NONE
                        : !capturedValues.isEmpty()
                                ? EscapeFlow.target(capturedValues.getFirst(), target.getName(), escaped)
                                : onFreshReceivers.contains(dynamic) ? Receiver.FRESH : Receiver.SHARED;
                CallSite site = new CallSite(target.getOwner().replace('/', '.'), target.getName(),
                        parameters(target.getDesc()), line);
                calls.merge(site, new Operands(receiver, List.of(), List.of()), Operands::and);
                boolean runDuringTheCall = lambdas.runDuringTheirCall().contains(dynamic);
                Map<Integer, ReceiverOrigin> context = runDuringTheCall
                        ? bodyContext(dynamic, frame, lambdas)
                        : Map.of();
                Set<AbstractInsnNode> bodyEntry = runDuringTheCall
                        ? EscapeFlow.escapedWhereRun(dynamic, escaped, lambdas, method, escapedBefore)
                        : Set.of();
                List<Invocation> invoked = invocations.getOrDefault(
                        target.getOwner() + "." + target.getName() + target.getDesc(), List.of());
                List<Analysis> bodies = body(owner, dynamic).stream()
                        .flatMap(body -> runDuringTheCall || invoked.isEmpty()
                                ? Stream.of(analyze(owner, body, context, bodyEntry, scope))
                                : invoked.stream().map(invocation -> analysisOf(owner, body.name + body.desc,
                                        seedsOf(invocation.operands(), escapedBefore.get(invocation.index())).slots(),
                                        scope)))
                        .toList();
                for (Analysis body : bodies) {
                    body.calls().forEach((bodySite, operands) -> calls.merge(bodySite, operands, Operands::and));
                    stores.addAll(body.sharedArrayStores());
                }
            } else if (isArrayStore(instruction.getOpcode())
                    && receiver(frame.getStack(frame.getStackSize() - 3), escaped) == Receiver.SHARED) {
                stores.add(new ArraySite(line));
            }
        }
        Set<AbstractInsnNode> allLetGo = letGo.stream().flatMap(Set::stream).collect(Collectors.toSet());
        ReceiverOrigin returned = returns.stream().reduce(Origins::merge).orElse(new ReceiverOrigin.Shared(1));
        Map<String, List<List<ReceiverOrigin>>> invoked = new HashMap<>();
        invocations.forEach((implementation, found) -> invoked.put(implementation,
                found.stream().map(Invocation::operands).toList()));
        return new Analysis(Map.copyOf(calls), Set.copyOf(stores), Set.copyOf(allLetGo), returned, Map.copyOf(holds),
                Map.copyOf(invoked));
    }

    private Map<String, List<Invocation>> invocations(AbstractInsnNode[] instructions, Frame<ReceiverOrigin>[] frames,
            Scope scope) {
        Map<String, List<Invocation>> invocations = new HashMap<>();
        for (int index = 0; index < instructions.length; index++) {
            if (frames[index] == null || !(instructions[index] instanceof MethodInsnNode call)) {
                continue;
            }
            int at = index;
            List<ReceiverOrigin> operands = consumedOperands(call, frames[index]);
            if (call.getOpcode() != Opcodes.INVOKESTATIC
                    && operands.getFirst() instanceof ReceiverOrigin.SeededLambda seeded) {
                List<ReceiverOrigin> invokedWith = new ArrayList<>(seeded.captured());
                invokedWith.addAll(operands.subList(1, operands.size()));
                invocations.computeIfAbsent(seeded.owner() + "." + seeded.key(), any -> new ArrayList<>())
                        .add(new Invocation(at, invokedWith));
                summarizeImplementation(seeded, operands.subList(1, operands.size()), call, scope)
                        .ifSome(summary -> addInvocations(invocations, summary, at));
            }
            if (runsLambdas(call.owner)) {
                ReceiverOrigin element = escape.elementOf(call, frames[index])
                        .fold(found -> found, () -> new ReceiverOrigin.Shared(1));
                for (ReceiverOrigin argument : stackTop(frames[index], Type.getArgumentTypes(call.desc).length)) {
                    if (argument instanceof ReceiverOrigin.SeededLambda seeded) {
                        List<ReceiverOrigin> invokedWith = new ArrayList<>(seeded.captured());
                        invokedWith.add(element);
                        invocations.computeIfAbsent(seeded.owner() + "." + seeded.key(), any -> new ArrayList<>())
                                .add(new Invocation(at, invokedWith));
                    }
                }
            }
            resolve(call).map(callee -> summarize(callee, operands, call, scope))
                    .ifSome(summary -> addInvocations(invocations, summary, at));
        }
        return invocations;
    }

    private static void addInvocations(Map<String, List<Invocation>> invocations, Summary summary, int index) {
        summary.invocations().forEach((implementation, calls) -> calls.forEach(operands ->
                invocations.computeIfAbsent(implementation, any -> new ArrayList<>())
                        .add(new Invocation(index, operands))));
    }

    private static Map<Integer, ReceiverOrigin> bodyContext(InvokeDynamicInsnNode site, Frame<ReceiverOrigin> frame,
            LambdaUses lambdas) {
        Map<Integer, ReceiverOrigin> context = capturedAt(site, frame);
        int local = stackTop(frame, Type.getArgumentTypes(site.desc).length).stream()
                .mapToInt(ReceiverOrigin::getSize)
                .sum();
        Option.fromNullable(lambdas.elements().get(site)).ifSome(element -> context.put(local, element));
        return context;
    }

    static Option<Handle> implementation(InvokeDynamicInsnNode dynamic) {
        return LibraryTypes.makesLambdas(dynamic.bsm.getOwner().replace('/', '.')) && dynamic.bsmArgs.length > 1
                && dynamic.bsmArgs[1] instanceof Handle target
                ? new Option.Some<>(target)
                : new Option.None<>();
    }

    private static Option<MethodNode> body(ClassMethods owner, InvokeDynamicInsnNode site) {
        return implementation(site)
                .filter(target -> isOwnLambda(target, owner.owner()))
                .flatMap(target -> Option.fromNullable(owner.methods().get(target.getName() + target.getDesc())));
    }

    private static Map<Integer, ReceiverOrigin> capturedAt(InvokeDynamicInsnNode site, Frame<ReceiverOrigin> frame) {
        Map<Integer, ReceiverOrigin> captured = new HashMap<>();
        int local = 0;
        for (ReceiverOrigin value : stackTop(frame, Type.getArgumentTypes(site.desc).length)) {
            captured.put(local, value);
            local += value.getSize();
        }
        return captured;
    }

    private static String parameters(String descriptor) {
        return descriptor.substring(0, descriptor.indexOf(')') + 1);
    }
}
