package org.danteplanner.backend.architecture;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Interpreter;

import org.danteplanner.backend.architecture.CallSummaries.Scope;
import org.danteplanner.backend.architecture.CallSummaries.Summary;
import org.danteplanner.backend.architecture.EscapeFlow.Contents;
import org.danteplanner.backend.architecture.LibraryTypes.ContainerMember;
import org.danteplanner.backend.architecture.LibraryTypes.Overload;
import org.danteplanner.backend.architecture.LibraryTypes.Role;
import org.danteplanner.backend.architecture.Origins.Merged;
import org.danteplanner.backend.architecture.Origins.ReceiverOrigin;
import org.danteplanner.backend.shared.failure.Option;

import static org.danteplanner.backend.architecture.Origins.partNews;

final class OriginInterpreter extends Interpreter<ReceiverOrigin> {

    private final BasicInterpreter basic = new BasicInterpreter();

    private final CallSummaries summaries;

    private final Contents contents;

    private final String owner;

    private final Map<Integer, ReceiverOrigin> captured;

    private final Scope scope;

    private final Set<InvokeDynamicInsnNode> mergedReferences = new HashSet<>();

    OriginInterpreter(CallSummaries summaries, Contents contents, String owner, Map<Integer, ReceiverOrigin> captured,
            Scope scope) {
        super(Opcodes.ASM9);
        this.summaries = summaries;
        this.contents = contents;
        this.owner = owner;
        this.captured = captured;
        this.scope = scope;
    }

    Set<InvokeDynamicInsnNode> mergedReferences() {
        return mergedReferences;
    }

    @Override
    public ReceiverOrigin newValue(Type type) {
        if (type == null) {
            return new ReceiverOrigin.Shared(1);
        }
        if (type.getSort() == Type.OBJECT && LibraryTypes.isImmutable(type.getClassName())) {
            return new ReceiverOrigin.Constant();
        }
        return type.getSort() == Type.VOID ? null : new ReceiverOrigin.Shared(type.getSize());
    }

    @Override
    public ReceiverOrigin newParameterValue(boolean isInstanceMethod, int local, Type type) {
        return captured.getOrDefault(local, newValue(type));
    }

    @Override
    public ReceiverOrigin newOperation(AbstractInsnNode instruction) throws AnalyzerException {
        if (instruction.getOpcode() == Opcodes.NEW) {
            return new ReceiverOrigin.Fresh(Set.of(instruction));
        }
        if (instruction.getOpcode() == Opcodes.ACONST_NULL) {
            return new ReceiverOrigin.Nothing();
        }
        if (instruction instanceof LdcInsnNode constant
                && (constant.cst instanceof String || constant.cst instanceof Type)) {
            return new ReceiverOrigin.Constant();
        }
        return shared(basic.newOperation(instruction));
    }

    @Override
    public ReceiverOrigin copyOperation(AbstractInsnNode instruction, ReceiverOrigin value) {
        return value;
    }

    @Override
    public ReceiverOrigin unaryOperation(AbstractInsnNode instruction, ReceiverOrigin value)
            throws AnalyzerException {
        return switch (instruction.getOpcode()) {
            case Opcodes.CHECKCAST -> LibraryTypes.isImmutable(((TypeInsnNode) instruction).desc.replace('/', '.'))
                    ? new ReceiverOrigin.Constant()
                    : value instanceof ReceiverOrigin.Part
                            && !summaries.isA(((TypeInsnNode) instruction).desc, Role.PART)
                            ? new ReceiverOrigin.Shared(1)
                            : value;
            case Opcodes.NEWARRAY, Opcodes.ANEWARRAY -> new ReceiverOrigin.Fresh(Set.of(instruction));
            case Opcodes.GETFIELD -> fieldOf((FieldInsnNode) instruction, value);
            default -> shared(basic.unaryOperation(instruction, BasicValue.REFERENCE_VALUE));
        };
    }

    private ReceiverOrigin fieldOf(FieldInsnNode field, ReceiverOrigin holder) {
        Type type = Type.getType(field.desc);
        boolean holdsParts = type.getSort() == Type.OBJECT && holdsParts(type);
        if (holdsParts && holder instanceof ReceiverOrigin.Lost lost) {
            return new ReceiverOrigin.Lost(contents.of(lost.news()));
        }
        return holdsParts && !partNews(holder).isEmpty()
                ? new ReceiverOrigin.Part(contents.of(partNews(holder)))
                : newValue(type);
    }

    @Override
    public ReceiverOrigin binaryOperation(AbstractInsnNode instruction, ReceiverOrigin value1,
            ReceiverOrigin value2) throws AnalyzerException {
        return shared(basic.binaryOperation(instruction, BasicValue.REFERENCE_VALUE, BasicValue.REFERENCE_VALUE));
    }

    @Override
    public ReceiverOrigin ternaryOperation(AbstractInsnNode instruction, ReceiverOrigin value1,
            ReceiverOrigin value2, ReceiverOrigin value3) {
        return null;
    }

    @Override
    public ReceiverOrigin naryOperation(AbstractInsnNode instruction, List<? extends ReceiverOrigin> values) {
        if (instruction.getOpcode() == Opcodes.MULTIANEWARRAY) {
            return new ReceiverOrigin.Fresh(Set.of(instruction));
        }
        if (instruction instanceof InvokeDynamicInsnNode dynamic) {
            return CallSummaries.implementation(dynamic)
                    .fold(target -> lambdaValue(dynamic, target, List.copyOf(values)),
                            () -> newValue(Type.getReturnType(dynamic.desc)));
        }
        MethodInsnNode call = (MethodInsnNode) instruction;
        Overload overload = Overload.of(call);
        List<ReceiverOrigin> operands = List.copyOf(values);
        if (LibraryTypes.returnsItsArgument(overload)) {
            return values.getFirst();
        }
        if (LibraryTypes.backsOntoItsArgument(overload)) {
            return partNews(values.getFirst()).isEmpty() ? new ReceiverOrigin.Shared(1) : values.getFirst();
        }
        if (LibraryTypes.buildsNew(overload)) {
            return new ReceiverOrigin.Fresh(Set.of(instruction));
        }
        if (call.getOpcode() != Opcodes.INVOKESTATIC && LibraryTypes.opensCursor(call.name, summaries.lineage(call.owner))) {
            return new ReceiverOrigin.Cursor(values.getFirst());
        }
        Type returnType = Type.getReturnType(call.desc);
        if (returnType.getSort() == Type.OBJECT && LibraryTypes.isImmutable(returnType.getClassName())) {
            return new ReceiverOrigin.Constant();
        }
        Option<Summary> summary = summaries.resolve(call)
                .map(callee -> summaries.summarize(callee, operands, instruction, scope));
        if (summary instanceof Option.None<Summary> && call.getOpcode() != Opcodes.INVOKESTATIC
                && values.getFirst() instanceof ReceiverOrigin.SeededLambda) {
            summary = summaries.summarizeImplementation(values.getFirst(), operands.subList(1, operands.size()),
                    instruction, scope);
        }
        if (summary instanceof Option.Some<Summary>(Summary found)) {
            return returnType.getSort() == Type.OBJECT || returnType.getSort() == Type.ARRAY
                    ? found.returned()
                    : newValue(returnType);
        }
        if (choiceOf(call, overload, operands) instanceof Option.Some<ReceiverOrigin>(ReceiverOrigin choice)) {
            return choice;
        }
        if (streamOf(call, overload, operands) instanceof Option.Some<ReceiverOrigin>(ReceiverOrigin stream)) {
            return stream;
        }
        if (call.getOpcode() != Opcodes.INVOKESTATIC
                && partOf(call, values.getFirst()) instanceof Option.Some<ReceiverOrigin>(ReceiverOrigin part)) {
            return part;
        }
        if (LibraryTypes.collectsToACollection(overload)
                && values.getFirst() instanceof ReceiverOrigin.ConstructorReference) {
            return new ReceiverOrigin.FreshCollector();
        }
        if (LibraryTypes.collectsWithACollector(overload) && values.getLast() instanceof ReceiverOrigin.FreshCollector) {
            return new ReceiverOrigin.Fresh(Set.of(instruction));
        }
        return newValue(Type.getReturnType(call.desc));
    }

    private Option<ReceiverOrigin> streamOf(MethodInsnNode call, Overload overload, List<ReceiverOrigin> operands) {
        if (LibraryTypes.streamsASpliterator(overload) && operands.getFirst() instanceof ReceiverOrigin.Cursor cursor
                && cursor.backing() instanceof ReceiverOrigin.Lost lost) {
            return new Option.Some<>(new ReceiverOrigin.StreamOf(new ReceiverOrigin.Lost(contents.of(lost.news()))));
        }
        if (LibraryTypes.streamsASpliterator(overload) && operands.getFirst() instanceof ReceiverOrigin.Cursor cursor
                && !partNews(cursor.backing()).isEmpty()) {
            return new Option.Some<>(new ReceiverOrigin.StreamOf(
                    new ReceiverOrigin.Part(contents.elementsOf(cursor.backing()))));
        }
        if (LibraryTypes.streamsNothing(overload)) {
            return new Option.Some<>(new ReceiverOrigin.StreamOf(new ReceiverOrigin.Nothing()));
        }
        if (LibraryTypes.streamsOneElement(overload)) {
            return new Option.Some<>(new ReceiverOrigin.StreamOf(partNews(operands.getFirst()).isEmpty()
                    ? new ReceiverOrigin.Shared(1)
                    : new ReceiverOrigin.Part(partNews(operands.getFirst()))));
        }
        if (call.getOpcode() == Opcodes.INVOKESTATIC) {
            return new Option.None<>();
        }
        ReceiverOrigin receiver = operands.getFirst();
        if (LibraryTypes.opensAStream(call.name) && summaries.isA(call.owner, Role.COLLECTION)
                && receiver instanceof ReceiverOrigin.Lost lost) {
            return new Option.Some<>(new ReceiverOrigin.StreamOf(new ReceiverOrigin.Lost(contents.of(lost.news()))));
        }
        if (LibraryTypes.opensAStream(call.name) && summaries.isA(call.owner, Role.COLLECTION)
                && !partNews(receiver).isEmpty()) {
            return new Option.Some<>(new ReceiverOrigin.StreamOf(new ReceiverOrigin.Part(contents.elementsOf(receiver))));
        }
        if (!(receiver instanceof ReceiverOrigin.StreamOf stream) || !summaries.isA(call.owner, Role.STREAM)) {
            return new Option.None<>();
        }
        if (LibraryTypes.keepsTheStream(call.name)) {
            return new Option.Some<>(stream);
        }
        if (call.name.equals("map") || call.name.equals("flatMap")) {
            ReceiverOrigin mapped = summaries.summarizeImplementation(operands.get(1), List.of(stream.element()), call,
                            scope)
                    .fold(Summary::returned, () -> new ReceiverOrigin.Shared(1));
            if (call.name.equals("map")) {
                return new Option.Some<>(new ReceiverOrigin.StreamOf(mapped));
            }
            return new Option.Some<>(mapped instanceof ReceiverOrigin.StreamOf
                    ? mapped
                    : new ReceiverOrigin.StreamOf(new ReceiverOrigin.Shared(1)));
        }
        return new Option.None<>();
    }

    private Option<ReceiverOrigin> choiceOf(MethodInsnNode call, Overload overload, List<ReceiverOrigin> operands) {
        Type returned = Type.getReturnType(call.desc);
        if (returned.getSort() != Type.OBJECT && returned.getSort() != Type.ARRAY) {
            return new Option.None<>();
        }
        if (call.getOpcode() == Opcodes.INVOKESTATIC) {
            return LibraryTypes.isStaticChoice(overload)
                    ? new Option.Some<>(merge(operands.getFirst(),
                            operands.size() > 1 && overload.name().endsWith("NonNullElse")
                                    ? operands.get(1)
                                    : new ReceiverOrigin.Shared(1)))
                    : new Option.None<>();
        }
        ReceiverOrigin receiver = operands.getFirst();
        if (LibraryTypes.isOptionalChoice(overload)) {
            return new Option.Some<>(merge(new ReceiverOrigin.Shared(1), operands.getLast()));
        }
        if (!summaries.isA(call.owner, Role.PART)) {
            return new Option.None<>();
        }
        ReceiverOrigin element = receiver instanceof ReceiverOrigin.Lost lost
                ? new ReceiverOrigin.Lost(contents.of(lost.news()))
                : partNews(receiver).isEmpty()
                        ? new ReceiverOrigin.Shared(1)
                        : new ReceiverOrigin.Part(contents.elementsOf(receiver));
        if (is(call.name, ContainerMember.DEFAULTING)) {
            return new Option.Some<>(merge(element, operands.getLast()));
        }
        return is(call.name, ContainerMember.ELEMENT_RESULT) ? new Option.Some<>(element) : new Option.None<>();
    }

    private Option<ReceiverOrigin> partOf(MethodInsnNode call, ReceiverOrigin receiver) {
        Type returned = Type.getReturnType(call.desc);
        if (returned.getSort() != Type.OBJECT) {
            return new Option.None<>();
        }
        if (receiver instanceof ReceiverOrigin.Lost lost) {
            boolean element = (is(call.name, ContainerMember.READ_OUT) && summaries.isA(call.owner, Role.PART))
                    || LibraryTypes.isElementMove(call.name);
            return new Option.Some<>(new ReceiverOrigin.Lost(element ? contents.of(lost.news()) : lost.news()));
        }
        if (receiver instanceof ReceiverOrigin.Cursor cursor && cursor.backing() instanceof ReceiverOrigin.Lost lost) {
            return LibraryTypes.isElementMove(call.name)
                    ? new Option.Some<>(new ReceiverOrigin.Lost(contents.of(lost.news())))
                    : new Option.None<>();
        }
        if (receiver instanceof ReceiverOrigin.Cursor cursor) {
            Set<AbstractInsnNode> backing = partNews(cursor.backing());
            return LibraryTypes.isElementMove(call.name) && holdsParts(returned) && !backing.isEmpty()
                    ? new Option.Some<>(new ReceiverOrigin.Part(contents.elementsOf(cursor.backing())))
                    : new Option.None<>();
        }
        Set<AbstractInsnNode> news = partNews(receiver);
        if (news.isEmpty()) {
            return new Option.None<>();
        }
        boolean container = summaries.isA(call.owner, Role.PART);
        if (container && is(call.name, ContainerMember.ENTRY_VIEW)) {
            return new Option.Some<>(new ReceiverOrigin.Entries(news));
        }
        if (container && is(call.name, ContainerMember.ENTRY_READ_OUT)) {
            return new Option.Some<>(new ReceiverOrigin.Part(news));
        }
        if (container && is(call.name, ContainerMember.VIEW)) {
            return new Option.Some<>(receiver);
        }
        boolean readOut = is(call.name, ContainerMember.READ_OUT) && container;
        if (!readOut && returned.getInternalName().equals(call.owner)) {
            return new Option.Some<>(receiver);
        }
        return readOut && holdsParts(returned)
                ? new Option.Some<>(new ReceiverOrigin.Part(contents.elementsOf(receiver)))
                : new Option.None<>();
    }

    private boolean holdsParts(Type type) {
        return LibraryTypes.holdsParts(type.getClassName(), summaries.lineage(type.getInternalName()));
    }

    private ReceiverOrigin lambdaValue(InvokeDynamicInsnNode dynamic, Handle target, List<ReceiverOrigin> values) {
        if (target.getTag() == Opcodes.H_NEWINVOKESPECIAL) {
            return new ReceiverOrigin.ConstructorReference();
        }
        if (CallSummaries.isOwnLambda(target, owner)) {
            return new ReceiverOrigin.Lambda(dynamic, values);
        }
        return new ReceiverOrigin.MethodReference(dynamic, values);
    }

    @Override
    public void returnOperation(AbstractInsnNode instruction, ReceiverOrigin value, ReceiverOrigin expected) {
    }

    @Override
    public ReceiverOrigin merge(ReceiverOrigin value1, ReceiverOrigin value2) {
        Merged merged = Origins.merged(value1, value2);
        mergedReferences.addAll(merged.mergedSites());
        return merged.value();
    }

    private static boolean is(String name, ContainerMember member) {
        return LibraryTypes.containerMember(name).fold(found -> found == member, () -> false);
    }

    private static ReceiverOrigin shared(BasicValue value) {
        return value == null ? null : new ReceiverOrigin.Shared(value.getSize());
    }

    static final class EdgeRecordingAnalyzer extends Analyzer<ReceiverOrigin> {

        private final List<Set<Integer>> successors;

        EdgeRecordingAnalyzer(OriginInterpreter interpreter, int size) {
            super(interpreter);
            this.successors = IntStream.range(0, size).<Set<Integer>>mapToObj(index -> new HashSet<>()).toList();
        }

        List<Set<Integer>> successors() {
            return successors;
        }

        @Override
        protected void newControlFlowEdge(int instruction, int successor) {
            successors.get(instruction).add(successor);
        }

        @Override
        protected boolean newControlFlowExceptionEdge(int instruction, int successor) {
            successors.get(instruction).add(successor);
            return true;
        }
    }
}
