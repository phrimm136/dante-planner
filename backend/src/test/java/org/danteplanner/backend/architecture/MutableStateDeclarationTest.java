package org.danteplanner.backend.architecture;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.ClassReader;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.ClassVisitor;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.Handle;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.Label;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.MethodVisitor;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.Opcodes;

import org.danteplanner.backend.shared.MutableState;

import static org.assertj.core.api.Assertions.assertThat;

class MutableStateDeclarationTest {

    private static final String ROOT = "org.danteplanner.backend";

    private static final String FIXTURE_PACKAGE = "org.danteplanner.fixture.mutablestate";

    private static final String ATOMIC_PACKAGE = "java.util.concurrent.atomic";

    private static final Set<String> IMMUTABLE_FACTORY_OWNERS = Set.of("java/util/List", "java/util/Map", "java/util/Set");

    private static final Set<String> IMMUTABLE_FACTORIES = Set.of("of", "copyOf", "ofEntries");

    private static final String COLLECTIONS_OWNER = "java/util/Collections";

    private static final String COLLECTORS_OWNER = "java/util/stream/Collectors";

    private static final String STREAM_OWNER = "java/util/stream/Stream";

    private static final String UNMODIFIABLE = "unmodifiable";

    private static final String TO_UNMODIFIABLE = "toUnmodifiable";

    private static final String COLLECT = "collect";

    private static final String CONSTRUCTOR = "<init>";

    private static final Set<String> INITIALIZERS = Set.of("<init>", "<clinit>");

    @Test
    void production_WhenScanned_DeclaresEveryMutableField() {
        assertThat(undeclaredIn(ImportedClasses.production(), ROOT))
                .as("a field that can change carries @MutableState: a non-final field, a mutable collection, "
                        + "map, array, atomic or ThreadLocal, or a collection-interface field that is not final or not "
                        + "assigned from List/Set/Map.of or copyOf, Collections.unmodifiable*, Stream.toList or a "
                        + "Collectors.toUnmodifiable* collect")
                .isEmpty();
    }

    @Test
    void fixture_WhenAFieldCanChangeWithoutTheDeclaration_IsNamed() {
        assertThat(undeclaredIn(new ClassFileImporter().importPackages(FIXTURE_PACKAGE), FIXTURE_PACKAGE))
                .containsExactlyInAnyOrder(
                        "MutableStateFixtures$Holders.arrayList",
                        "MutableStateFixtures$Holders.builtList",
                        "MutableStateFixtures$Holders.reassignable",
                        "MutableStateFixtures$Holders.labels",
                        "MutableStateFixtures$Holders.counter",
                        "MutableStateFixtures$Holders.injected",
                        "MutableStateFixtures$Holders.collectedMutably",
                        "MutableStateFixtures$Holders.grownWhenAsked",
                        "MutableStateFixtures$Holders.grownOtherwise",
                        "MutableStateFixtures$Holders.wrappedGiven",
                        "MutableStateFixtures$Holders.wrappedAlias",
                        "MutableStateFixtures$Holders.wrappedGetter",
                        "MutableStateFixtures$Tag.INTERNED",
                        "MutableStateFixtures$Helper.attempts",
                        "MutableStateFixtures$Helper.cache",
                        "MutableStateFixtures$Statics.CURRENT",
                        "MutableStateFixtures$Statics.SEEN");
    }

    private static Set<String> undeclaredIn(JavaClasses classes, String within) {
        Set<String> undeclared = new TreeSet<>();
        for (JavaClass owner : classes) {
            if (!owner.getPackageName().startsWith(within)) {
                continue;
            }
            for (JavaField field : owner.getFields()) {
                if (inScope(field) && !field.isAnnotatedWith(MutableState.class) && canChange(field)) {
                    undeclared.add(owner.getName().substring(owner.getPackageName().length() + 1) + "." + field.getName());
                }
            }
        }
        return undeclared;
    }

    private static boolean inScope(JavaField field) {
        Set<JavaModifier> modifiers = field.getModifiers();
        return !modifiers.contains(JavaModifier.SYNTHETIC)
                && (modifiers.contains(JavaModifier.STATIC) || Effects.isDeclaringState(field.getOwner()));
    }

    private static boolean canChange(JavaField field) {
        JavaClass type = field.getRawType();
        if (!field.getModifiers().contains(JavaModifier.FINAL)) {
            return true;
        }
        if (type.isArray() || type.getPackageName().equals(ATOMIC_PACKAGE) || type.isAssignableTo(ThreadLocal.class)) {
            return true;
        }
        if (!type.isAssignableTo(Collection.class) && !type.isAssignableTo(Map.class)) {
            return false;
        }
        return !type.isInterface()
                || !field.getModifiers().contains(JavaModifier.FINAL)
                || !assignedOnlyFromImmutableFactories(field);
    }

    private static boolean assignedOnlyFromImmutableFactories(JavaField field) {
        String owner = field.getOwner().getName().replace('.', '/');
        List<Boolean> assignments = new ArrayList<>();
        try (InputStream bytes = MutableStateDeclarationTest.class.getResourceAsStream("/" + owner + ".class")) {
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                        String[] exceptions) {
                    return INITIALIZERS.contains(name) ? new AssignmentSources(owner, field.getName(), assignments) : null;
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return !assignments.isEmpty() && !assignments.contains(false);
    }

    private static final class AssignmentSources extends MethodVisitor {

        private final String owner;
        private final String field;
        private final List<Boolean> assignments;
        private boolean lastIsImmutableFactory;
        private boolean collectorIsUnmodifiable;
        private boolean lastIsFresh;

        private AssignmentSources(String owner, String field, List<Boolean> assignments) {
            super(Opcodes.ASM9);
            this.owner = owner;
            this.field = field;
            this.assignments = assignments;
        }

        private void produced() {
            lastIsImmutableFactory = false;
            lastIsFresh = false;
        }

        @Override
        public void visitMethodInsn(int opcode, String callOwner, String name, String descriptor, boolean isInterface) {
            if (callOwner.equals(COLLECTORS_OWNER)) {
                collectorIsUnmodifiable = name.startsWith(TO_UNMODIFIABLE);
            }
            boolean collects = callOwner.equals(STREAM_OWNER) && name.equals(COLLECT);
            boolean wrapsAFreshValue = opcode == Opcodes.INVOKESTATIC && callOwner.equals(COLLECTIONS_OWNER)
                    && name.startsWith(UNMODIFIABLE) && lastIsFresh;
            lastIsImmutableFactory = opcode == Opcodes.INVOKESTATIC && IMMUTABLE_FACTORY_OWNERS.contains(callOwner)
                    && IMMUTABLE_FACTORIES.contains(name)
                    || wrapsAFreshValue
                    || callOwner.equals(STREAM_OWNER) && name.equals("toList")
                    || collects && collectorIsUnmodifiable;
            lastIsFresh = collects || opcode == Opcodes.INVOKESPECIAL && name.equals(CONSTRUCTOR);
        }

        @Override
        public void visitFieldInsn(int opcode, String fieldOwner, String name, String descriptor) {
            if ((opcode == Opcodes.PUTFIELD || opcode == Opcodes.PUTSTATIC) && fieldOwner.equals(owner)
                    && name.equals(field)) {
                assignments.add(lastIsImmutableFactory);
            }
            produced();
            collectorIsUnmodifiable = false;
        }

        @Override
        public void visitVarInsn(int opcode, int var) {
            produced();
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            if (opcode != Opcodes.CHECKCAST) {
                produced();
            }
        }

        @Override
        public void visitInsn(int opcode) {
            produced();
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap, Object... arguments) {
            produced();
        }

        @Override
        public void visitLdcInsn(Object value) {
            produced();
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            produced();
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            produced();
        }

        @Override
        public void visitLabel(Label label) {
            produced();
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            produced();
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            produced();
        }
    }
}
