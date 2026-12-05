package org.danteplanner.backend.architecture;

import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaModifier;

import org.danteplanner.backend.shared.MutableState;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

final class Effects {

    private static final String ROOT = "org.danteplanner.backend";

    private static final List<String> PURE_PREFIXES = List.of(
            "java.lang.String", "java.lang.StringBuilder", "java.lang.Character", "java.lang.Integer",
            "java.lang.Long", "java.lang.Boolean", "java.lang.Math", "java.lang.Object",
            "java.lang.Enum", "java.lang.Record", "java.lang.Number", "java.lang.Double",
            "java.lang.CharSequence", "java.lang.Iterable", "java.lang.Comparable", "java.lang.Class",
            "java.lang.Throwable", "java.lang.Exception", "java.lang.RuntimeException",
            "java.lang.IllegalArgumentException", "java.lang.IllegalStateException",
            "java.lang.NullPointerException", "java.lang.UnsupportedOperationException",
            "java.lang.MatchException", "java.lang.runtime.", "java.lang.invoke.",
            "java.util.", "java.time.", "java.math.", "java.nio.charset.", "java.sql.SQLException",
            "java.security.MessageDigest", "org.hibernate.exception.ConstraintViolationException",
            "tools.jackson.", "com.networknt.schema.", "io.jsonwebtoken.",
            "org.springframework.util.Assert", "org.springframework.http.ProblemDetail",
            "org.springframework.web.ErrorResponseException", "org.springframework.web.method.HandlerMethod",
            "java.io.IOException", "java.net.URI", "org.springframework.util.StringUtils",
            "io.lettuce.core.RedisURI$Builder",
            "org.springframework.data.redis.connection.RedisPassword", "org.jsoup.safety.Safelist",
            "org.springframework.data.domain.PageRequest", "org.springframework.beans.TypeMismatchException",
            "[");

    private static final String CONSTRUCTOR = "<init>";

    private static final Map<String, Set<String>> PURE_METHODS = Map.ofEntries(
            Map.entry("org.springframework.security.core.Authentication", Set.of(
                    "getPrincipal", "getName", "getAuthorities", "getDetails", "getCredentials", "isAuthenticated")),
            Map.entry("org.jsoup.Jsoup", Set.of("clean")),
            Map.entry("io.lettuce.core.RedisURI", Set.of("builder")),
            Map.entry("org.springframework.data.redis.connection.RedisStandaloneConfiguration", Set.of(CONSTRUCTOR)),
            Map.entry("org.springframework.boot.jdbc.autoconfigure.DataSourceProperties", Set.of(
                    "getUrl", "getUsername", "getPassword")),
            Map.entry("jakarta.servlet.http.Cookie", Set.of(CONSTRUCTOR)),
            Map.entry("org.springframework.security.web.util.matcher.IpAddressMatcher", Set.of(
                    CONSTRUCTOR + "(java.lang.String)", "matches(java.lang.String)")),
            Map.entry("javax.crypto.Cipher", Set.of(
                    "getInstance", "doFinal", "init(int, java.security.Key, java.security.spec.AlgorithmParameterSpec)")),
            Map.entry("javax.crypto.spec.GCMParameterSpec", Set.of(CONSTRUCTOR)),
            Map.entry("javax.crypto.spec.SecretKeySpec", Set.of(CONSTRUCTOR)),
            Map.entry("javax.crypto.AEADBadTagException", Set.of(CONSTRUCTOR)));

    private static final Set<String> EFFECTFUL_JDK = Set.of(
            "java.lang.Object.wait", "java.lang.Object.notify", "java.lang.Object.notifyAll",
            "java.lang.ThreadLocal.set", "java.lang.ThreadLocal.remove", "java.lang.ThreadLocal.get",
            "java.lang.Thread.sleep", "java.lang.System.nanoTime", "java.lang.System.currentTimeMillis");

    private static final List<String> STATELESS_BY_CONTRACT = List.of(
            "jakarta.persistence.Entity", "jakarta.persistence.Embeddable", "jakarta.persistence.MappedSuperclass",
            "org.springframework.boot.context.properties.ConfigurationProperties", "lombok.Generated");

    private static final String CONCURRENT_PACKAGE = "java.util.concurrent";

    private static final Set<String> OBJECT_METHODS = Set.of("equals", "hashCode", "toString");

    private static final Set<String> CLOCK_FACTORIES = Arrays.stream(Clock.class.getMethods())
            .filter(method -> Modifier.isStatic(method.getModifiers()))
            .map(Method::getName)
            .collect(Collectors.toUnmodifiableSet());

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
        Map<String, List<String>> effects = new LinkedHashMap<>();
        Map<String, List<String>> chainTo = new HashMap<>();
        Deque<JavaCodeUnit> pending = new ArrayDeque<>();
        pending.push(root);
        chainTo.put(name(root), List.of(name(root)));

        while (!pending.isEmpty()) {
            JavaCodeUnit unit = pending.pop();
            List<String> chain = chainTo.get(name(unit));
            collectFieldEffects(unit, within, chain, effects, permitted);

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
                    for (JavaCodeUnit callee : callees) {
                        if (!opaque.test(callee) && !chainTo.containsKey(name(callee))) {
                            List<String> next = new ArrayList<>(chain);
                            next.add(callee.getOwner().getSimpleName() + "." + callee.getName());
                            chainTo.put(name(callee), next);
                            pending.push(callee);
                        }
                    }
                    continue;
                }
                String target = owner + "." + call.getName();
                if (EFFECTFUL_JDK.contains(target) || call.getName().equals("now") || isEffectfulUtility(call)) {
                    effects.putIfAbsent("jdk " + target, chain);
                } else if (owner.startsWith("org.slf4j.")) {
                    effects.putIfAbsent("log", chain);
                } else if (!isPureOwner(owner) && !isPureMethod(call)) {
                    effects.putIfAbsent("external " + target, chain);
                }
            }
        }
        return effects;
    }

    private static boolean isPureMethod(JavaAccess<?> call) {
        Set<String> admitted = PURE_METHODS.getOrDefault(call.getTargetOwner().getFullName(), Set.of());
        return admitted.contains(call.getName()) || admitted.contains(overload(call));
    }

    private static String overload(JavaAccess<?> call) {
        List<String> parameters = call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                ? target.getRawParameterTypes().stream().map(JavaClass::getName).toList()
                : List.of();
        return call.getName() + "(" + String.join(", ", parameters) + ")";
    }

    private static boolean isPureOwner(String owner) {
        return PURE_PREFIXES.stream().anyMatch(pure -> pure.endsWith(".") || pure.equals("[")
                ? owner.startsWith(pure)
                : owner.equals(pure));
    }

    private static void collectFieldEffects(JavaCodeUnit unit, String within, List<String> chain,
            Map<String, List<String>> effects, Predicate<JavaAccess<?>> permitted) {
        for (JavaFieldAccess access : unit.getFieldAccesses()) {
            JavaClass fieldOwner = access.getTargetOwner();
            if (!fieldOwner.getFullName().startsWith(within) || permitted.test(access)) {
                continue;
            }
            Optional<JavaField> field = access.getTarget().resolveMember();
            if (field.map(resolved -> resolved.getModifiers().contains(JavaModifier.SYNTHETIC)).orElse(false)) {
                continue;
            }
            boolean isStatic = field.map(resolved -> resolved.getModifiers().contains(JavaModifier.STATIC)).orElse(false);
            boolean isSettled = field.map(Effects::isSettled).orElse(false);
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
        List<JavaCodeUnit> found = new ArrayList<>();
        if (target.resolveMember().isEmpty() && OBJECT_METHODS.contains(target.getName())) {
            for (JavaClass implementation : target.getOwner().getAllSubclasses()) {
                implementation.getCodeUnits().stream()
                        .filter(candidate -> candidate.getName().equals(target.getName()))
                        .filter(candidate -> candidate.getRawParameterTypes().equals(target.getRawParameterTypes()))
                        .forEach(found::add);
            }
        }
        for (JavaCodeUnit member : target.resolveMember().stream().map(JavaCodeUnit.class::cast).toList()) {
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
                    inheritedBy(implementation, member, within).ifPresent(found::add);
                }
            }
        }
        return found;
    }

    private static Optional<JavaCodeUnit> inheritedBy(JavaClass implementation, JavaCodeUnit member, String within) {
        return implementation.getAllRawSuperclasses().stream()
                .filter(superclass -> superclass.getFullName().startsWith(within))
                .flatMap(superclass -> superclass.getCodeUnits().stream())
                .filter(candidate -> candidate.getName().equals(member.getName()))
                .filter(candidate -> candidate.getRawParameterTypes().equals(member.getRawParameterTypes()))
                .filter(Effects::isInheritable)
                .findFirst();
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
                && target.getEnclosingClass().isPresent()
                && topLevel(target).equals(topLevel(call.getOriginOwner()));
    }

    private static JavaClass topLevel(JavaClass type) {
        JavaClass current = type;
        while (current.getEnclosingClass().isPresent()) {
            current = current.getEnclosingClass().get();
        }
        return current;
    }

    static boolean isDeclaringState(JavaClass owner) {
        return !owner.isRecord() && STATELESS_BY_CONTRACT.stream().noneMatch(owner::isAnnotatedWith);
    }

    static boolean isSingleton(JavaClass owner) {
        return isBean(owner) || owner.getAllSubclasses().stream().anyMatch(Effects::isBean);
    }

    private static boolean isBean(JavaClass owner) {
        return owner.isMetaAnnotatedWith("org.springframework.stereotype.Component")
                || owner.getMethodsWithReturnTypeOfSelf().stream()
                        .anyMatch(factory -> factory.isAnnotatedWith("org.springframework.context.annotation.Bean"));
    }

    private static boolean isEffectfulUtility(JavaAccess<?> call) {
        String owner = call.getTargetOwner().getFullName();
        String name = call.getName();
        boolean noArguments = call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                && target.getRawParameterTypes().isEmpty();
        return owner.startsWith(CONCURRENT_PACKAGE)
                || owner.equals("java.util.Random")
                || owner.startsWith("java.util.Timer")
                || (owner.equals("java.util.UUID") && name.equals("randomUUID"))
                || (owner.equals("java.util.Date") && name.equals(CONSTRUCTOR) && noArguments)
                || (owner.equals("java.time.Clock") && !CLOCK_FACTORIES.contains(name));
    }

    static String name(JavaCodeUnit unit) {
        return unit.getOwner().getFullName() + "." + unit.getName()
                + unit.getRawParameterTypes().stream().map(JavaClass::getSimpleName).toList();
    }
}
