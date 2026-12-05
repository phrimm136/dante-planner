package org.danteplanner.backend.architecture;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import jakarta.persistence.Entity;

import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.ClassReader;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.ClassVisitor;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.Handle;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.Label;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.MethodVisitor;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.Opcodes;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.Type;

final class ProofKeyFlow {

    private static final int LABEL = -1;

    private static final int STEP_LIMIT = 10_000;

    private static final String ASSERT = "org/springframework/util/Assert";

    private static final String OBJECTS = "java/util/Objects";

    private static final String EQUALS = "(Ljava/lang/Object;)Z";

    private static final Set<String> BOXES = Set.of("java/lang/Boolean", "java/lang/Byte", "java/lang/Character",
            "java/lang/Short", "java/lang/Integer", "java/lang/Long", "java/lang/Float", "java/lang/Double");

    private ProofKeyFlow() {
    }

    private record Insn(int opcode, String owner, String name, String descriptor, int var, Label target,
            Label label) {

        static Insn of(int opcode) {
            return new Insn(opcode, "", "", "", -1, null, null);
        }

        boolean isLabel(Label other) {
            return opcode == LABEL && label.equals(other);
        }
    }

    static boolean reachesTheWrite(JavaCodeUnit body, int parameter, Class<?> proof, String accessor) {
        Method method = (Method) body.reflect();
        List<Insn> code = instructions(body.getOwner().getName(), method);
        int slot = slotOf(method, parameter);
        String owner = Type.getInternalName(proof);
        return IntStream.range(0, code.size())
                .filter(index -> readsTheKey(code, index, owner, accessor, slot))
                .anyMatch(index -> keyReachesAWriteOrACheck(code, index));
    }

    private static int slotOf(Method method, int parameter) {
        return 1 + IntStream.range(0, parameter)
                .map(index -> Type.getType(method.getParameterTypes()[index]).getSize())
                .sum();
    }

    private static boolean readsTheKey(List<Insn> code, int index, String owner, String accessor, int slot) {
        Insn insn = code.get(index);
        return insn.opcode() == Opcodes.INVOKEVIRTUAL && insn.owner().equals(owner) && insn.name().equals(accessor)
                && insn.descriptor().startsWith("()")
                && IntStream.iterate(index - 1, at -> at >= 0, at -> at - 1)
                        .mapToObj(code::get)
                        .filter(previous -> previous.opcode() != LABEL)
                        .limit(1)
                        .anyMatch(load -> load.opcode() == Opcodes.ALOAD && load.var() == slot);
    }

    private static boolean keyReachesAWriteOrACheck(List<Insn> code, int read) {
        Deque<Boolean> stack = new ArrayDeque<>();
        stack.push(true);
        Set<Integer> keyedLocals = new HashSet<>();
        int at = read + 1;
        for (int step = 0; step < STEP_LIMIT && at < code.size(); step++) {
            if (!stack.contains(true) && keyedLocals.isEmpty()) {
                return false;
            }
            Insn insn = code.get(at);
            int opcode = insn.opcode();
            at++;
            if (opcode == LABEL || opcode == Opcodes.NOP || opcode == Opcodes.IINC
                    || opcode == Opcodes.CHECKCAST || (opcode >= Opcodes.I2L && opcode <= Opcodes.I2S)) {
                continue;
            }
            if (opcode >= Opcodes.ILOAD && opcode <= Opcodes.ALOAD) {
                stack.push(keyedLocals.contains(insn.var()));
            } else if (opcode >= Opcodes.ISTORE && opcode <= Opcodes.ASTORE) {
                if (pop(stack, 1)) {
                    keyedLocals.add(insn.var());
                } else {
                    keyedLocals.remove(insn.var());
                }
            } else if ((opcode >= Opcodes.ACONST_NULL && opcode <= Opcodes.LDC) || opcode == Opcodes.GETSTATIC
                    || opcode == Opcodes.NEW) {
                stack.push(false);
            } else if (opcode == Opcodes.DUP) {
                stack.push(!stack.isEmpty() && stack.peek());
            } else if (opcode >= Opcodes.LCMP && opcode <= Opcodes.DCMPG) {
                stack.push(pop(stack, 2));
            } else if ((opcode >= Opcodes.IALOAD && opcode <= Opcodes.SALOAD)
                    || (opcode >= Opcodes.IADD && opcode <= Opcodes.DREM)
                    || (opcode >= Opcodes.ISHL && opcode <= Opcodes.LXOR)) {
                pop(stack, 2);
                stack.push(false);
            } else if ((opcode >= Opcodes.INEG && opcode <= Opcodes.DNEG) || opcode == Opcodes.GETFIELD
                    || opcode == Opcodes.NEWARRAY || opcode == Opcodes.ANEWARRAY || opcode == Opcodes.ARRAYLENGTH
                    || opcode == Opcodes.INSTANCEOF) {
                pop(stack, 1);
                stack.push(false);
            } else if (opcode >= Opcodes.IASTORE && opcode <= Opcodes.SASTORE) {
                pop(stack, 3);
            } else if (opcode == Opcodes.POP || opcode == Opcodes.PUTSTATIC || opcode == Opcodes.MONITORENTER
                    || opcode == Opcodes.MONITOREXIT) {
                pop(stack, 1);
            } else if (opcode == Opcodes.PUTFIELD) {
                pop(stack, 2);
            } else if (opcode >= Opcodes.INVOKEVIRTUAL && opcode <= Opcodes.INVOKEDYNAMIC) {
                int arguments = Type.getArgumentTypes(insn.descriptor()).length
                        + (opcode == Opcodes.INVOKESTATIC || opcode == Opcodes.INVOKEDYNAMIC ? 0 : 1);
                boolean keyed = pop(stack, arguments);
                if (keyed && opcode != Opcodes.INVOKEDYNAMIC && (writesTheKey(insn) || insn.owner().equals(ASSERT))) {
                    return true;
                }
                if (!insn.descriptor().endsWith(")V")) {
                    stack.push(keyed && carriesTheKey(insn));
                }
            } else if ((opcode >= Opcodes.IFEQ && opcode <= Opcodes.IFLE) || opcode == Opcodes.IFNULL
                    || opcode == Opcodes.IFNONNULL || (opcode >= Opcodes.IF_ICMPEQ && opcode <= Opcodes.IF_ACMPNE)) {
                boolean keyed = pop(stack, opcode >= Opcodes.IF_ICMPEQ && opcode <= Opcodes.IF_ACMPNE ? 2 : 1);
                if (keyed && (endsInACheck(code, at) || endsInACheck(code, indexOf(code, insn.target())))) {
                    return true;
                }
            } else if (opcode == Opcodes.GOTO) {
                at = indexOf(code, insn.target());
            } else {
                return false;
            }
        }
        return false;
    }

    private static boolean pop(Deque<Boolean> stack, int values) {
        boolean keyed = false;
        for (int popped = 0; popped < values; popped++) {
            keyed |= !stack.isEmpty() && stack.pop();
        }
        return keyed;
    }

    private static boolean writesTheKey(Insn call) {
        Class<?> owner = loaded(call.owner());
        boolean entity = owner.isAnnotationPresent(Entity.class);
        return (entity && (call.opcode() == Opcodes.INVOKESTATIC || call.name().equals("<init>")
                        || call.name().startsWith("set")))
                || (owner.getSimpleName().endsWith("Builder") && owner.getEnclosingClass() != null
                        && owner.getEnclosingClass().isAnnotationPresent(Entity.class))
                || (jakarta.persistence.Query.class.isAssignableFrom(owner) && call.name().equals("setParameter"));
    }

    private static boolean carriesTheKey(Insn call) {
        return (BOXES.contains(call.owner()) && (call.name().equals("valueOf") || call.name().endsWith("Value")))
                || (call.name().equals("equals") && call.descriptor().equals(EQUALS))
                || (call.owner().equals(OBJECTS) && call.name().equals("equals"));
    }

    private static boolean endsInACheck(List<Insn> code, int from) {
        int at = from;
        for (int step = 0; step < STEP_LIMIT && at < code.size(); step++) {
            Insn insn = code.get(at);
            if (insn.opcode() == Opcodes.ATHROW
                    || (insn.opcode() == Opcodes.INVOKESTATIC && insn.owner().equals(ASSERT))) {
                return true;
            }
            if (insn.opcode() == Opcodes.GOTO) {
                at = indexOf(code, insn.target());
            } else if ((insn.opcode() >= Opcodes.IFEQ && insn.opcode() <= Opcodes.RETURN)
                    || insn.opcode() == Opcodes.IFNULL || insn.opcode() == Opcodes.IFNONNULL) {
                return false;
            } else {
                at++;
            }
        }
        return false;
    }

    private static int indexOf(List<Insn> code, Label label) {
        return IntStream.range(0, code.size())
                .filter(index -> code.get(index).isLabel(label))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no label " + label + " in the walked body"));
    }

    private static Class<?> loaded(String internalName) {
        try {
            return Class.forName(internalName.replace('/', '.'), false, ProofKeyFlow.class.getClassLoader());
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException("a fragment calls a class the test cannot load: " + internalName,
                    missing);
        }
    }

    private static List<Insn> instructions(String className, Method method) {
        String descriptor = Type.getMethodDescriptor(method);
        List<Insn> code = new ArrayList<>();
        try (InputStream bytes = ProofKeyFlow.class.getResourceAsStream("/" + className.replace('.', '/')
                + ".class")) {
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {

                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String signature,
                        String[] exceptions) {
                    return name.equals(method.getName()) && desc.equals(descriptor) ? recorder(code) : null;
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (code.isEmpty()) {
            throw new IllegalStateException("no bytecode for " + className + "." + method.getName() + descriptor);
        }
        return code;
    }

    private static MethodVisitor recorder(List<Insn> code) {
        return new MethodVisitor(Opcodes.ASM9) {

            @Override
            public void visitLabel(Label label) {
                code.add(new Insn(LABEL, "", "", "", -1, null, label));
            }

            @Override
            public void visitInsn(int opcode) {
                code.add(Insn.of(opcode));
            }

            @Override
            public void visitIntInsn(int opcode, int operand) {
                code.add(Insn.of(opcode));
            }

            @Override
            public void visitVarInsn(int opcode, int var) {
                code.add(new Insn(opcode, "", "", "", var, null, null));
            }

            @Override
            public void visitTypeInsn(int opcode, String type) {
                code.add(new Insn(opcode, type, "", "", -1, null, null));
            }

            @Override
            public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
                code.add(new Insn(opcode, owner, name, descriptor, -1, null, null));
            }

            @Override
            public void visitMethodInsn(int opcode, String owner, String name, String descriptor,
                    boolean isInterface) {
                code.add(new Insn(opcode, owner, name, descriptor, -1, null, null));
            }

            @Override
            public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap,
                    Object... arguments) {
                code.add(new Insn(Opcodes.INVOKEDYNAMIC, "", name, descriptor, -1, null, null));
            }

            @Override
            public void visitJumpInsn(int opcode, Label label) {
                code.add(new Insn(opcode, "", "", "", -1, label, null));
            }

            @Override
            public void visitLdcInsn(Object value) {
                code.add(Insn.of(Opcodes.LDC));
            }

            @Override
            public void visitIincInsn(int var, int increment) {
                code.add(Insn.of(Opcodes.IINC));
            }

            @Override
            public void visitTableSwitchInsn(int min, int max, Label fallback, Label... labels) {
                code.add(Insn.of(Opcodes.TABLESWITCH));
            }

            @Override
            public void visitLookupSwitchInsn(Label fallback, int[] keys, Label[] labels) {
                code.add(Insn.of(Opcodes.LOOKUPSWITCH));
            }

            @Override
            public void visitMultiANewArrayInsn(String descriptor, int dimensions) {
                code.add(Insn.of(Opcodes.MULTIANEWARRAY));
            }
        };
    }
}
