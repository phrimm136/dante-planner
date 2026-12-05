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

    private static final Set<String> ASSERTIONS = Set.of("isTrue", "state");

    private static final String OBJECTS = "java/util/Objects";

    private static final String EQUALS = "(Ljava/lang/Object;)Z";

    private static final Set<String> BOXES = Set.of("java/lang/Boolean", "java/lang/Byte", "java/lang/Character",
            "java/lang/Short", "java/lang/Integer", "java/lang/Long", "java/lang/Float", "java/lang/Double");

    private ProofKeyFlow() {
    }

    private enum Flow { KEY, EQUAL_IS_TRUE, EQUAL_IS_ZERO, FALSE, OTHER }

    private enum Goal {
        WRITE_OR_CHECK(Flow.EQUAL_IS_TRUE), THROW_ON_UNEQUAL(Flow.FALSE);

        private final Flow assertedCondition;

        Goal(Flow assertedCondition) {
            this.assertedCondition = assertedCondition;
        }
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
        Deque<Flow> stack = new ArrayDeque<>();
        stack.push(Flow.KEY);
        return walk(code, read + 1, stack, new HashSet<>(), Goal.WRITE_OR_CHECK);
    }

    private static boolean walk(List<Insn> code, int from, Deque<Flow> stack, Set<Integer> keyedLocals, Goal goal) {
        int at = from;
        for (int step = 0; step < STEP_LIMIT && at < code.size(); step++) {
            if (goal == Goal.WRITE_OR_CHECK && keyedLocals.isEmpty()
                    && stack.stream().allMatch(value -> value == Flow.OTHER || value == Flow.FALSE)) {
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
                stack.push(keyedLocals.contains(insn.var()) ? Flow.KEY : Flow.OTHER);
            } else if (opcode >= Opcodes.ISTORE && opcode <= Opcodes.ASTORE) {
                if (pop(stack, 1).contains(Flow.KEY)) {
                    keyedLocals.add(insn.var());
                } else {
                    keyedLocals.remove(insn.var());
                }
            } else if (opcode == Opcodes.ICONST_0) {
                stack.push(Flow.FALSE);
            } else if ((opcode >= Opcodes.ACONST_NULL && opcode <= Opcodes.LDC) || opcode == Opcodes.GETSTATIC
                    || opcode == Opcodes.NEW) {
                stack.push(Flow.OTHER);
            } else if (opcode == Opcodes.DUP) {
                stack.push(stack.isEmpty() ? Flow.OTHER : stack.peek());
            } else if (opcode >= Opcodes.LCMP && opcode <= Opcodes.DCMPG) {
                stack.push(comparesTheKey(pop(stack, 2)) ? Flow.EQUAL_IS_ZERO : Flow.OTHER);
            } else if ((opcode >= Opcodes.IALOAD && opcode <= Opcodes.SALOAD)
                    || (opcode >= Opcodes.IADD && opcode <= Opcodes.DREM)
                    || (opcode >= Opcodes.ISHL && opcode <= Opcodes.LXOR)) {
                pop(stack, 2);
                stack.push(Flow.OTHER);
            } else if ((opcode >= Opcodes.INEG && opcode <= Opcodes.DNEG) || opcode == Opcodes.GETFIELD
                    || opcode == Opcodes.NEWARRAY || opcode == Opcodes.ANEWARRAY || opcode == Opcodes.ARRAYLENGTH
                    || opcode == Opcodes.INSTANCEOF) {
                pop(stack, 1);
                stack.push(Flow.OTHER);
            } else if (opcode >= Opcodes.IASTORE && opcode <= Opcodes.SASTORE) {
                pop(stack, 3);
            } else if (opcode == Opcodes.POP || opcode == Opcodes.PUTSTATIC || opcode == Opcodes.MONITORENTER
                    || opcode == Opcodes.MONITOREXIT) {
                pop(stack, 1);
            } else if (opcode == Opcodes.PUTFIELD) {
                pop(stack, 2);
            } else if (opcode >= Opcodes.INVOKEVIRTUAL && opcode <= Opcodes.INVOKEDYNAMIC) {
                List<Flow> arguments = pop(stack, Type.getArgumentTypes(insn.descriptor()).length
                        + (opcode == Opcodes.INVOKESTATIC || opcode == Opcodes.INVOKEDYNAMIC ? 0 : 1));
                if (goal == Goal.WRITE_OR_CHECK && opcode != Opcodes.INVOKEDYNAMIC && arguments.contains(Flow.KEY)
                        && writesTheKey(insn)) {
                    return true;
                }
                if (assertsItsFirstArgument(insn) && arguments.get(0) == goal.assertedCondition) {
                    return true;
                }
                if (!insn.descriptor().endsWith(")V")) {
                    stack.push(resultOf(insn, arguments));
                }
            } else if (opcode == Opcodes.IFEQ || opcode == Opcodes.IFNE) {
                Flow condition = pop(stack, 1).get(0);
                boolean jumpsWhenEqual = condition == Flow.EQUAL_IS_TRUE ? opcode == Opcodes.IFNE
                        : opcode == Opcodes.IFEQ;
                if (goal == Goal.THROW_ON_UNEQUAL) {
                    return false;
                }
                if ((condition == Flow.EQUAL_IS_TRUE || condition == Flow.EQUAL_IS_ZERO)
                        && throwsOnUnequal(code, jumpsWhenEqual ? at : indexOf(code, insn.target()), stack,
                                keyedLocals)) {
                    return true;
                }
            } else if (opcode >= Opcodes.IF_ICMPEQ && opcode <= Opcodes.IF_ACMPNE) {
                boolean compared = comparesTheKey(pop(stack, 2));
                if (goal == Goal.THROW_ON_UNEQUAL) {
                    return false;
                }
                boolean jumpsWhenEqual = opcode == Opcodes.IF_ICMPEQ || opcode == Opcodes.IF_ACMPEQ;
                if (compared && (jumpsWhenEqual || opcode == Opcodes.IF_ICMPNE || opcode == Opcodes.IF_ACMPNE)
                        && throwsOnUnequal(code, jumpsWhenEqual ? at : indexOf(code, insn.target()), stack,
                                keyedLocals)) {
                    return true;
                }
            } else if ((opcode >= Opcodes.IFLT && opcode <= Opcodes.IFLE) || opcode == Opcodes.IFNULL
                    || opcode == Opcodes.IFNONNULL) {
                pop(stack, 1);
                if (goal == Goal.THROW_ON_UNEQUAL) {
                    return false;
                }
            } else if (opcode == Opcodes.GOTO) {
                at = indexOf(code, insn.target());
            } else {
                return opcode == Opcodes.ATHROW && goal == Goal.THROW_ON_UNEQUAL;
            }
        }
        return false;
    }

    private static boolean throwsOnUnequal(List<Insn> code, int unequal, Deque<Flow> stack, Set<Integer> keyedLocals) {
        return walk(code, unequal, new ArrayDeque<>(stack), new HashSet<>(keyedLocals), Goal.THROW_ON_UNEQUAL);
    }

    private static List<Flow> pop(Deque<Flow> stack, int values) {
        List<Flow> popped = new ArrayList<>();
        for (int count = 0; count < values; count++) {
            popped.add(0, stack.isEmpty() ? Flow.OTHER : stack.pop());
        }
        return popped;
    }

    private static boolean comparesTheKey(List<Flow> operands) {
        return operands.stream().filter(operand -> operand == Flow.KEY).count() == 1;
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

    private static boolean assertsItsFirstArgument(Insn call) {
        return call.opcode() == Opcodes.INVOKESTATIC && call.owner().equals(ASSERT)
                && ASSERTIONS.contains(call.name()) && call.descriptor().startsWith("(Z");
    }

    private static Flow resultOf(Insn call, List<Flow> arguments) {
        if (BOXES.contains(call.owner()) && (call.name().equals("valueOf") || call.name().endsWith("Value"))) {
            return arguments.contains(Flow.KEY) ? Flow.KEY : Flow.OTHER;
        }
        boolean equality = (call.name().equals("equals") && call.descriptor().equals(EQUALS))
                || (call.owner().equals(OBJECTS) && call.name().equals("equals"));
        return equality && comparesTheKey(arguments) ? Flow.EQUAL_IS_TRUE : Flow.OTHER;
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
