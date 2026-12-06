package org.danteplanner.backend.architecture;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.RecordComponentNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

import static org.assertj.core.api.Assertions.assertThat;

class RecordCopiesCollectionsTest {

    private static final String ROOT = "org.danteplanner.backend";

    private static final String FIXTURE_PACKAGE = "org.danteplanner.fixture.recordcopies";

    private static final Map<String, String> COPIED_INTERFACES = Map.of(
            "Ljava/util/List;", "java/util/List",
            "Ljava/util/Set;", "java/util/Set",
            "Ljava/util/Map;", "java/util/Map");

    private static final String COPY_OF = "copyOf";

    private static final String CONSTRUCTOR = "<init>";

    private static final String PARAMETER = "the constructor parameter";

    private static final AbstractInsnNode PARAMETER_ENTRY = new InsnNode(Opcodes.NOP);

    @Test
    void production_WhenScanned_CopiesEveryCollectionComponentOfABuiltRecord() {
        assertThat(violationsIn(ImportedClasses.production(), ROOT))
                .as("a record that production code constructs stores each List, Set or Map component as the direct "
                        + "result of List.copyOf, Set.copyOf or Map.copyOf in its canonical constructor, and declares "
                        + "a collection component as List, Set or Map; a record only Jackson or Spring builds is exempt")
                .isEmpty();
    }

    @Test
    void fixture_WhenARecordStoresAnUncopiedCollection_IsNamed() {
        assertThat(violationsIn(new ClassFileImporter().importPackages(FIXTURE_PACKAGE), FIXTURE_PACKAGE))
                .containsExactlyInAnyOrder(
                        "RecordCopiesFixtures$RawList.items stores " + PARAMETER,
                        "RecordCopiesFixtures$WrappedList.items stores Collections.unmodifiableList",
                        "RecordCopiesFixtures$ConditionallyCopied.items stores List.copyOf, " + PARAMETER,
                        "RecordCopiesFixtures$ConcreteList.items is declared java.util.ArrayList, not List, Set or Map",
                        "RecordCopiesFixtures$DeclaredIterable.items is declared java.lang.Iterable, not List, Set or Map",
                        "RecordCopiesFixtures$Shape$Many.parts stores " + PARAMETER);
    }

    private static Set<String> violationsIn(JavaClasses classes, String within) {
        return classes.stream()
                .filter(type -> type.getPackageName().startsWith(within))
                .filter(JavaClass::isRecord)
                .filter(RecordCopiesCollectionsTest::isBuiltByProduction)
                .flatMap(record -> violationsOf(record, within))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static boolean isBuiltByProduction(JavaClass record) {
        return Stream.concat(record.getConstructorCallsToSelf().stream(),
                        record.getConstructorReferencesToSelf().stream())
                .map(JavaAccess::getOrigin)
                .anyMatch(origin -> !(origin instanceof JavaConstructor && origin.getOwner().equals(record)));
    }

    private static Stream<String> violationsOf(JavaClass record, String within) {
        ClassNode node = classNode(record);
        String name = record.getName().substring(within.length() + 1);
        List<RecordComponentNode> components = node.recordComponents == null ? List.of() : node.recordComponents;
        String canonical = components.stream()
                .map(component -> component.descriptor)
                .collect(Collectors.joining("", "(", ")V"));
        MethodNode constructor = node.methods.stream()
                .filter(method -> method.name.equals(CONSTRUCTOR) && method.desc.equals(canonical))
                .toList()
                .getFirst();
        Frame<SourceValue>[] frames = frames(node.name, constructor);
        return components.stream()
                .flatMap(component -> violationOf(record, name, component, node.name, constructor, frames).stream());
    }

    private static Set<String> violationOf(JavaClass record, String name, RecordComponentNode component, String owner,
            MethodNode constructor, Frame<SourceValue>[] frames) {
        String copied = COPIED_INTERFACES.get(component.descriptor);
        if (copied == null) {
            JavaClass type = record.getField(component.name).getRawType();
            boolean collection = type.isAssignableTo(Collection.class) || type.isAssignableTo(Map.class)
                    || type.isEquivalentTo(Iterable.class);
            return collection
                    ? Set.of(name + "." + component.name + " is declared " + type.getName() + ", not List, Set or Map")
                    : Set.of();
        }
        Set<Source> sources = new HashSet<>();
        for (AbstractInsnNode insn : constructor.instructions) {
            if (insn instanceof FieldInsnNode store && store.getOpcode() == Opcodes.PUTFIELD
                    && store.owner.equals(owner) && store.name.equals(component.name)) {
                sources.addAll(sourcesOf(top(frames[constructor.instructions.indexOf(insn)]), constructor, frames,
                        new HashSet<>()));
            }
        }
        if (sources.stream().allMatch(source -> source.isCopyFrom(copied))) {
            return Set.of();
        }
        String stored = sources.stream().map(Source::description).sorted().collect(Collectors.joining(", "));
        return Set.of(name + "." + component.name + " stores " + stored);
    }

    private static Set<Source> sourcesOf(SourceValue value, MethodNode constructor, Frame<SourceValue>[] frames,
            Set<AbstractInsnNode> seen) {
        Set<Source> sources = new HashSet<>();
        for (AbstractInsnNode insn : value.insns) {
            if (insn == PARAMETER_ENTRY) {
                sources.add(new Source.Parameter());
                continue;
            }
            if (!seen.add(insn)) {
                continue;
            }
            Frame<SourceValue> frame = frames[constructor.instructions.indexOf(insn)];
            switch (insn.getOpcode()) {
                case Opcodes.ALOAD -> sources.addAll(
                        sourcesOf(frame.getLocal(((VarInsnNode) insn).var), constructor, frames, seen));
                case Opcodes.ASTORE, Opcodes.CHECKCAST, Opcodes.DUP -> sources.addAll(
                        sourcesOf(top(frame), constructor, frames, seen));
                default -> sources.add(new Source.Produced(insn));
            }
        }
        return sources;
    }

    private static SourceValue top(Frame<SourceValue> frame) {
        return frame.getStack(frame.getStackSize() - 1);
    }

    private static String describe(AbstractInsnNode insn) {
        return switch (insn) {
            case MethodInsnNode call -> simpleName(call.owner) + "." + call.name;
            case FieldInsnNode field -> "field " + simpleName(field.owner) + "." + field.name;
            case TypeInsnNode type when type.getOpcode() == Opcodes.NEW -> "new " + simpleName(type.desc);
            default -> insn.getOpcode() == Opcodes.ACONST_NULL ? "null" : "opcode " + insn.getOpcode();
        };
    }

    private static String simpleName(String internalName) {
        return internalName.substring(internalName.lastIndexOf('/') + 1);
    }

    private static Frame<SourceValue>[] frames(String owner, MethodNode constructor) {
        try {
            return new Analyzer<>(new SourceInterpreter(Opcodes.ASM9) {
                @Override
                public SourceValue newParameterValue(boolean isInstanceMethod, int local, Type type) {
                    return new SourceValue(type.getSize(), PARAMETER_ENTRY);
                }
            }).analyze(owner, constructor);
        } catch (AnalyzerException e) {
            throw new IllegalStateException("cannot analyze the canonical constructor of " + owner, e);
        }
    }

    private static ClassNode classNode(JavaClass record) {
        String resource = "/" + record.getName().replace('.', '/') + ".class";
        try (InputStream bytes = RecordCopiesCollectionsTest.class.getResourceAsStream(resource)) {
            ClassNode node = new ClassNode();
            new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return node;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private sealed interface Source {

        record Parameter() implements Source {
        }

        record Produced(AbstractInsnNode insn) implements Source {
        }

        default String description() {
            return switch (this) {
                case Parameter _ -> PARAMETER;
                case Produced(AbstractInsnNode insn) -> describe(insn);
            };
        }

        default boolean isCopyFrom(String copied) {
            return this instanceof Produced(MethodInsnNode call) && call.getOpcode() == Opcodes.INVOKESTATIC
                    && call.owner.equals(copied) && call.name.equals(COPY_OF);
        }
    }
}
