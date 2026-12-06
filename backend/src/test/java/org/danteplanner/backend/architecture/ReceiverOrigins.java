package org.danteplanner.backend.architecture;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaMethodReference;
import com.tngtech.archunit.core.domain.JavaModifier;
import org.objectweb.asm.Type;

import org.danteplanner.backend.architecture.Origins.ArraySite;
import org.danteplanner.backend.architecture.Origins.CallSite;
import org.danteplanner.backend.architecture.Origins.Operands;
import org.danteplanner.backend.architecture.Origins.Receiver;
import org.danteplanner.backend.architecture.Origins.SeedSlot;
import org.danteplanner.backend.shared.failure.Option;

final class ReceiverOrigins {

    private static final ReceiverOrigins UNREADABLE = new ReceiverOrigins(Map.of(), Set.of());

    private static final Map<String, String> PRIMITIVE_DESCRIPTORS = Stream.of(
                    Type.VOID_TYPE, Type.BOOLEAN_TYPE, Type.CHAR_TYPE, Type.BYTE_TYPE, Type.SHORT_TYPE,
                    Type.INT_TYPE, Type.FLOAT_TYPE, Type.LONG_TYPE, Type.DOUBLE_TYPE)
            .collect(Collectors.toUnmodifiableMap(Type::getClassName, Type::getDescriptor));

    private final Map<CallSite, Operands> calls;

    private final Set<ArraySite> sharedArrayStores;

    private ReceiverOrigins(Map<CallSite, Operands> calls, Set<ArraySite> sharedArrayStores) {
        this.calls = calls;
        this.sharedArrayStores = sharedArrayStores;
    }

    static ReceiverOrigins of(JavaCodeUnit unit, List<SeedSlot> seed, CallSummaries summaries) {
        return summaries.analysisOf(unit.getOwner().getName(), unit.getName() + descriptor(unit), seed)
                .fold(analysis -> new ReceiverOrigins(analysis.calls(), analysis.sharedArrayStores()),
                        () -> UNREADABLE);
    }

    List<SeedSlot> seedOf(JavaAccess<?> access) {
        return operandsAt(access).fold(Operands::seed, List::of);
    }

    Receiver receiverOf(JavaAccess<?> access) {
        if (access instanceof JavaConstructorCall) {
            return Receiver.NONE;
        }
        Receiver unmatched = isStaticTarget(access) ? Receiver.NONE : Receiver.SHARED;
        return siteOf(access).fold(site -> calls.containsKey(site) ? calls.get(site).receiver() : unmatched,
                () -> Receiver.NONE);
    }

    boolean isFreshArgument(JavaAccess<?> access, int index) {
        return argumentOf(access, index) == Receiver.FRESH;
    }

    Receiver argumentOf(JavaAccess<?> access, int index) {
        return operandsAt(access)
                .filter(operands -> index < operands.arguments().size())
                .fold(operands -> operands.arguments().get(index), () -> Receiver.SHARED);
    }

    boolean storesIntoSharedArray() {
        return !sharedArrayStores.isEmpty();
    }

    private Option<Operands> operandsAt(JavaAccess<?> access) {
        return siteOf(access).flatMap(site -> Option.fromNullable(calls.get(site)));
    }

    private static boolean isStaticTarget(JavaAccess<?> access) {
        return access.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                && Option.from(target.resolveMember())
                        .fold(member -> member.getModifiers().contains(JavaModifier.STATIC), () -> false);
    }

    private static Option<CallSite> siteOf(JavaAccess<?> access) {
        if (!(access instanceof JavaMethodCall || access instanceof JavaMethodReference
                || access instanceof JavaConstructorCall)
                || !(access.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target)) {
            return new Option.None<>();
        }
        String parameters = target.getRawParameterTypes().stream()
                .map(ReceiverOrigins::descriptor)
                .collect(Collectors.joining("", "(", ")"));
        return new Option.Some<>(new CallSite(access.getTargetOwner().getName(), access.getName(), parameters,
                access.getLineNumber()));
    }

    private static String descriptor(JavaCodeUnit unit) {
        return unit.getRawParameterTypes().stream()
                .map(ReceiverOrigins::descriptor)
                .collect(Collectors.joining("", "(", ")")) + descriptor(unit.getRawReturnType());
    }

    private static String descriptor(JavaClass type) {
        if (type.isArray()) {
            return type.getName().replace('.', '/');
        }
        return PRIMITIVE_DESCRIPTORS.getOrDefault(type.getName(), "L" + type.getName().replace('.', '/') + ";");
    }
}
