package org.danteplanner.backend.architecture;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaModifier;

import org.danteplanner.backend.architecture.Origins.SeedSlot;
import org.danteplanner.backend.shared.MutableState;
import org.danteplanner.backend.shared.failure.Option;

final class Effects {

    private static final String ROOT = "org.danteplanner.backend";

    private static final List<String> STATELESS_BY_CONTRACT = List.of(
            "jakarta.persistence.Entity", "jakarta.persistence.Embeddable", "jakarta.persistence.MappedSuperclass",
            "org.springframework.boot.context.properties.ConfigurationProperties", "lombok.Generated");

    private static final Set<String> OBJECT_METHODS = Set.of("equals", "hashCode", "toString");

    private Effects() {
    }

    static Map<String, List<String>> reachableFrom(JavaCodeUnit root) {
        return reachableFrom(root, ROOT, unit -> false);
    }

    static Map<String, List<String>> reachableFrom(JavaCodeUnit root, String within, Predicate<JavaCodeUnit> opaque) {
        return reachableFrom(root, within, opaque, call -> false);
    }

    static Map<String, List<String>> reachableFrom(JavaCodeUnit root, String within, Predicate<JavaCodeUnit> opaque,
            Predicate<JavaAccess<?>> permitted) {
        CallSummaries summaries = new CallSummaries();
        Map<String, List<String>> effects = new LinkedHashMap<>();
        Map<Visit, List<String>> chainTo = new HashMap<>();
        Deque<Visit> pending = new ArrayDeque<>();
        Visit start = new Visit(root, List.of());
        pending.push(start);
        chainTo.put(start, List.of(name(root)));

        while (!pending.isEmpty()) {
            Visit visit = pending.pop();
            JavaCodeUnit unit = visit.unit();
            List<String> chain = chainTo.get(visit);
            collectFieldEffects(unit, within, chain, effects, permitted);
            ReceiverOrigins origins = ReceiverOrigins.of(unit, visit.seed(), summaries);
            if (origins.storesIntoSharedArray()) {
                effects.putIfAbsent("array-write", chain);
            }

            for (JavaAccess<?> call : callsFrom(unit)) {
                if (permitted.test(call) || call.getTargetOwner().isAnnotation()) {
                    continue;
                }
                String owner = call.getTargetOwner().getFullName();
                if (owner.startsWith(within)) {
                    if (isLocalFunction(call)) {
                        continue;
                    }
                    List<JavaCodeUnit> callees = callees(call, within);
                    if (callees.isEmpty() && !OBJECT_METHODS.contains(call.getName())) {
                        effects.putIfAbsent("port " + call.getTargetOwner().getSimpleName() + "." + call.getName(), chain);
                    }
                    List<SeedSlot> seed = callees.size() == 1 ? origins.seedOf(call) : List.of();
                    for (JavaCodeUnit callee : callees) {
                        Visit next = new Visit(callee, seed);
                        if (!opaque.test(callee) && !chainTo.containsKey(next)) {
                            List<String> calleeChain = new ArrayList<>(chain);
                            calleeChain.add(callee.getOwner().getSimpleName() + "." + callee.getName());
                            chainTo.put(next, calleeChain);
                            pending.push(next);
                        }
                    }
                    continue;
                }
                LibraryEffects.of(call, origins).ifSome(effect -> effects.putIfAbsent(effect, chain));
            }
        }
        return effects;
    }

    private record Visit(JavaCodeUnit unit, List<SeedSlot> seed) {
    }

    private static void collectFieldEffects(JavaCodeUnit unit, String within, List<String> chain,
            Map<String, List<String>> effects, Predicate<JavaAccess<?>> permitted) {
        for (JavaFieldAccess access : unit.getFieldAccesses()) {
            JavaClass fieldOwner = access.getTargetOwner();
            if (!fieldOwner.getFullName().startsWith(within) || permitted.test(access)) {
                continue;
            }
            Option<JavaField> field = Option.from(access.getTarget().resolveMember());
            if (field.fold(resolved -> resolved.getModifiers().contains(JavaModifier.SYNTHETIC), () -> false)) {
                continue;
            }
            boolean isStatic = field.fold(resolved -> resolved.getModifiers().contains(JavaModifier.STATIC), () -> false);
            boolean isSettled = field.fold(Effects::isSettled, () -> false);
            String member = fieldOwner.getSimpleName() + "." + access.getName();
            if (access.getAccessType() == JavaFieldAccess.AccessType.SET && !unit.isConstructor()) {
                effects.putIfAbsent("field-write " + member, chain);
            } else if (isStatic && !isSettled) {
                effects.putIfAbsent("static-field " + member, chain);
            } else if (!isStatic && !isSettled && isDeclaringState(fieldOwner)) {
                effects.putIfAbsent((isSingleton(fieldOwner) ? "bean-field " : "instance-field ") + member, chain);
            }
        }
    }

    private static List<JavaAccess<?>> callsFrom(JavaCodeUnit unit) {
        List<JavaAccess<?>> calls = new ArrayList<>();
        calls.addAll(unit.getMethodCallsFromSelf());
        calls.addAll(unit.getConstructorCallsFromSelf());
        calls.addAll(unit.getMethodReferencesFromSelf());
        calls.addAll(unit.getConstructorReferencesFromSelf());
        return calls;
    }

    private static List<JavaCodeUnit> callees(JavaAccess<?> call, String within) {
        if (!(call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target)) {
            return List.of();
        }
        Option<JavaCodeUnit> resolved = Option.from(target.resolveMember()).map(JavaCodeUnit.class::cast);
        List<JavaCodeUnit> found = new ArrayList<>();
        if (resolved instanceof Option.None<JavaCodeUnit> && OBJECT_METHODS.contains(target.getName())) {
            for (JavaClass implementation : target.getOwner().getAllSubclasses()) {
                implementation.getCodeUnits().stream()
                        .filter(candidate -> candidate.getName().equals(target.getName()))
                        .filter(candidate -> candidate.getRawParameterTypes().equals(target.getRawParameterTypes()))
                        .forEach(found::add);
            }
        }
        for (JavaCodeUnit member : resolved.stream().toList()) {
            boolean isAbstract = member.getModifiers().contains(JavaModifier.ABSTRACT);
            if (!isAbstract) {
                found.add(member);
            }
            if (isOverridable(member)) {
                for (JavaClass implementation : member.getOwner().getAllSubclasses()) {
                    implementation.getCodeUnits().stream()
                            .filter(candidate -> candidate.getName().equals(member.getName()))
                            .filter(candidate -> candidate.getRawParameterTypes().equals(member.getRawParameterTypes()))
                            .filter(candidate -> !candidate.getModifiers().contains(JavaModifier.ABSTRACT))
                            .forEach(found::add);
                    inheritedBy(implementation, member, within).ifSome(found::add);
                }
            }
        }
        return found;
    }

    private static Option<JavaCodeUnit> inheritedBy(JavaClass implementation, JavaCodeUnit member, String within) {
        return Option.from(implementation.getAllRawSuperclasses().stream()
                .filter(superclass -> superclass.getFullName().startsWith(within))
                .flatMap(superclass -> superclass.getCodeUnits().stream())
                .filter(candidate -> candidate.getName().equals(member.getName()))
                .filter(candidate -> candidate.getRawParameterTypes().equals(member.getRawParameterTypes()))
                .filter(Effects::isInheritable)
                .findFirst());
    }

    private static boolean isInheritable(JavaCodeUnit candidate) {
        return Set.of(JavaModifier.ABSTRACT, JavaModifier.PRIVATE, JavaModifier.STATIC).stream()
                .noneMatch(candidate.getModifiers()::contains);
    }

    private static boolean isOverridable(JavaCodeUnit member) {
        return !member.isConstructor()
                && Set.of(JavaModifier.FINAL, JavaModifier.PRIVATE, JavaModifier.STATIC).stream()
                        .noneMatch(member.getModifiers()::contains);
    }

    private static boolean isSettled(JavaField field) {
        return field.getModifiers().contains(JavaModifier.FINAL) && !field.isAnnotatedWith(MutableState.class);
    }

    private static boolean isLocalFunction(JavaAccess<?> call) {
        JavaClass target = call.getTargetOwner();
        return target.isInterface()
                && target.isAnnotatedWith(FunctionalInterface.class)
                && !target.getModifiers().contains(JavaModifier.PUBLIC)
                && Option.from(target.getEnclosingClass()) instanceof Option.Some
                && topLevel(target).equals(topLevel(call.getOriginOwner()));
    }

    private static JavaClass topLevel(JavaClass type) {
        JavaClass current = type;
        while (Option.from(current.getEnclosingClass()) instanceof Option.Some<JavaClass>(JavaClass enclosing)) {
            current = enclosing;
        }
        return current;
    }

    static boolean isDeclaringState(JavaClass owner) {
        return !owner.isRecord() && STATELESS_BY_CONTRACT.stream().noneMatch(owner::isAnnotatedWith);
    }

    private static boolean isSingleton(JavaClass owner) {
        return isBean(owner) || owner.getAllSubclasses().stream().anyMatch(Effects::isBean);
    }

    private static boolean isBean(JavaClass owner) {
        return owner.isMetaAnnotatedWith("org.springframework.stereotype.Component")
                || owner.getMethodsWithReturnTypeOfSelf().stream()
                        .anyMatch(factory -> factory.isAnnotatedWith("org.springframework.context.annotation.Bean"));
    }

    static String name(JavaCodeUnit unit) {
        return unit.getOwner().getFullName() + "." + unit.getName()
                + unit.getRawParameterTypes().stream().map(JavaClass::getSimpleName).toList();
    }
}
