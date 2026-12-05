package org.danteplanner.backend.architecture;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Table;

import org.springframework.core.ResolvableType;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaMethodCall;

import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.planner.repository.LockedPlanners;
import org.danteplanner.backend.planner.repository.PlannerLocks;
import org.danteplanner.backend.shared.lock.UnlockedByDecision;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableAccount;

final class UnprovenWrites {

    static final Set<String> GATED_TABLES = Set.of("planner", "planner_content", "planner_publication",
            "planner_moderation", "planner_catalog", "planner_entity_filter", "planner_keyword_filter", "planner_stats",
            "users", "planner_comments", "planner_comment_content", "planner_comment_stats", "planner_comment_votes",
            "moderation_actions", "planner_votes", "planner_subscriptions", "planner_reports", "planner_comment_reports");

    static final Set<String> AGGREGATE_TABLES = Set.of("planner_content", "planner_publication", "planner_moderation",
            "planner_catalog", "planner_entity_filter", "planner_keyword_filter");

    static final Set<Class<?>> PROOF_TYPES = Set.of(HeldAccount.class, OwnedAccount.class, DeactivatedAccount.class,
            PurgeableAccount.class, LockedPlanner.class, LockedPlanners.class, UnrestrictedMember.class,
            StaffMember.class);

    static final Set<Class<?>> PLANNER_PROOFS = Set.of(LockedPlanner.class, LockedPlanners.class);

    private static final Map<Class<?>, String> KEY_ACCESSORS = Map.of(
            LockedPlanner.class, "id", LockedPlanners.class, "ownerId");

    private static final String ACCOUNT_KEY_ACCESSOR = "userId";

    private static final String EQUALS = "(?<![<>!])=\\s*";

    private static final Pattern UPDATE = Pattern.compile("(?is)\\s*UPDATE\\b.*");

    private static final Pattern SET_KEYWORD = Pattern.compile("(?i)\\bSET\\b");

    private static final Pattern WHERE_KEYWORD = Pattern.compile("(?i)\\bWHERE\\b");

    private static final Pattern ARGUMENT_LISTS = Pattern.compile("(?i)\\b(VALUES|CALL\\s+\\w+)\\s*\\(");

    private static final Set<Class<?>> LOCK_ENTRY_POINTS = Set.of(AccountLocks.class, PlannerLocks.class);

    private static final Pattern DERIVED_READ = Pattern.compile("(find|read|get|query|search|stream|count|exists)([A-Z].*)?");

    private static final Set<String> ENTITY_MANAGER_WRITES = Set.of("persist", "merge", "remove");

    private static final String SPRING = "org.springframework.";

    private static final String PROJECT = "org.danteplanner.";

    private UnprovenWrites() {
    }

    record GatedMethod(Class<?> repository, Method method, boolean modifies) {

        String key() {
            return repository.getName() + "." + method.getName() + Arrays.stream(method.getParameterTypes())
                    .map(Class::getName).collect(Collectors.joining(", ", "(", ")"));
        }

        boolean inherited() {
            return method.getDeclaringClass().getName().startsWith(SPRING);
        }

        @Override
        public String toString() {
            return key() + (modifies ? " modifies" : " reads");
        }
    }

    static Map<String, String> unproven(Iterable<JavaClass> classes) {
        Collection<JavaClass> all = collected(classes);
        Map<String, String> breaches = new TreeMap<>();
        gatedRepositories(all).stream()
                .flatMap(repository -> methodsOf(repository, all).stream())
                .filter(GatedMethod::modifies)
                .filter(gated -> !gated.method().isAnnotationPresent(UnlockedByDecision.class))
                .forEach(gated -> breachOf(gated, all).findFirst()
                        .ifPresent(breach -> breaches.put(gated.key(), breach)));
        return breaches;
    }

    private static Stream<String> breachOf(GatedMethod gated, Collection<JavaClass> classes) {
        if (!readsAProof(gated, classes)) {
            return Stream.of("unproven");
        }
        List<Parameter> proofs = proofsOf(gated.method());
        Query query = gated.method().getAnnotation(Query.class);
        return query == null
                ? fragmentBreaches(gated, proofs, classes)
                : queryBreaches(gated, proofs, query.value(), classes);
    }

    private static Stream<String> queryBreaches(GatedMethod gated, List<Parameter> proofs, String query,
            Collection<JavaClass> classes) {
        List<Parameter> keyed = selecting(proofs, query);
        return Stream.of(
                        proofs.stream().anyMatch(proof -> excludes(proof, query)) ? "excluding by its proof" : "",
                        keyed.isEmpty() ? "selecting without its proof" : "",
                        aggregateWithoutAPlannerProof(gated, keyed, classes) ? "aggregate without a planner proof" : "")
                .filter(breach -> !breach.isEmpty());
    }

    private static Stream<String> fragmentBreaches(GatedMethod gated, List<Parameter> proofs,
            Collection<JavaClass> classes) {
        List<Parameter> keyed = writingTheKey(gated, proofs, classes);
        return Stream.of(
                        keyed.isEmpty() ? "writing without its proof's key" : "",
                        aggregateWithoutAPlannerProof(gated, keyed, classes) ? "aggregate without a planner proof" : "")
                .filter(breach -> !breach.isEmpty());
    }

    private static boolean aggregateWithoutAPlannerProof(GatedMethod gated, List<Parameter> keyed,
            Collection<JavaClass> classes) {
        return writesAggregate(gated, classes)
                && keyed.stream().noneMatch(proof -> PLANNER_PROOFS.contains(proof.getType()));
    }

    private static List<Parameter> proofsOf(Method method) {
        return Arrays.stream(method.getParameters())
                .filter(parameter -> PROOF_TYPES.contains(parameter.getType()))
                .toList();
    }

    private static List<Parameter> selecting(List<Parameter> proofs, String query) {
        String selection = withoutSetClause(query);
        return proofs.stream()
                .filter(proof -> Pattern.compile(EQUALS + Pattern.quote(keyOf(proof))).matcher(selection).find()
                        || argumentLists(selection).anyMatch(arguments -> arguments.contains(keyOf(proof))))
                .toList();
    }

    private static List<Parameter> writingTheKey(GatedMethod gated, List<Parameter> proofs,
            Collection<JavaClass> classes) {
        List<JavaCodeUnit> bodies = bodiesOf(gated.method(), classes).toList();
        List<Parameter> parameters = List.of(gated.method().getParameters());
        return proofs.stream()
                .filter(proof -> !bodies.isEmpty() && bodies.stream().allMatch(body -> ProofKeyFlow.reachesTheWrite(
                        body, parameters.indexOf(proof), proof.getType(), accessorOf(proof))))
                .toList();
    }

    private static boolean excludes(Parameter proof, String query) {
        return Pattern.compile("(<>|!=)\\s*" + Pattern.quote(":#{#" + nameOf(proof) + ".")).matcher(query).find();
    }

    private static String keyOf(Parameter proof) {
        return ":#{#" + nameOf(proof) + "." + accessorOf(proof) + "()}";
    }

    private static String accessorOf(Parameter proof) {
        return KEY_ACCESSORS.getOrDefault(proof.getType(), ACCOUNT_KEY_ACCESSOR);
    }

    private static String withoutSetClause(String query) {
        if (!UPDATE.matcher(query).matches()) {
            return query;
        }
        int set = topLevel(SET_KEYWORD, query, 0);
        int where = set < 0 ? -1 : topLevel(WHERE_KEYWORD, query, set);
        return set < 0 ? query : query.substring(0, set) + (where < 0 ? "" : query.substring(where));
    }

    private static int topLevel(Pattern keyword, String query, int from) {
        Matcher matcher = keyword.matcher(query);
        matcher.region(from, query.length());
        while (matcher.find()) {
            if (depthAt(query, matcher.start()) == 0) {
                return matcher.start();
            }
        }
        return -1;
    }

    private static int depthAt(String query, int index) {
        return query.substring(0, index).chars().map(UnprovenWrites::depthChange).sum();
    }

    private static int depthChange(int character) {
        return switch (character) {
            case '(' -> 1;
            case ')' -> -1;
            default -> 0;
        };
    }

    private static Stream<String> argumentLists(String query) {
        Matcher matcher = ARGUMENT_LISTS.matcher(query);
        List<String> lists = new ArrayList<>();
        while (matcher.find()) {
            int open = matcher.end() - 1;
            int close = open + 1;
            while (close < query.length() && depthAt(query.substring(open), close - open) > 0) {
                close++;
            }
            lists.add(query.substring(open, close));
        }
        return lists.stream();
    }

    private static boolean writesAggregate(GatedMethod gated, Collection<JavaClass> classes) {
        return AGGREGATE_TABLES.contains(tableOf(gated.repository()))
                || Arrays.stream(gated.method().getParameterTypes()).anyMatch(UnprovenWrites::isAggregateEntity)
                || bodiesOf(gated.method(), classes).anyMatch(body -> body.getCallsFromSelf().stream()
                        .anyMatch(call -> isAggregateEntity(call.getTargetOwner().reflect())));
    }

    private static boolean isAggregateEntity(Class<?> type) {
        Table table = type.getAnnotation(Table.class);
        return table != null && AGGREGATE_TABLES.contains(table.name());
    }

    static List<String> misplacedDecisions(Class<?> repository, Collection<JavaClass> classes) {
        return methodsOf(repository, classes).stream()
                .filter(gated -> gated.method().isAnnotationPresent(UnlockedByDecision.class))
                .flatMap(gated -> Stream.of(
                        gated.method().getAnnotation(UnlockedByDecision.class).value().isBlank()
                                ? Stream.of(gated.key() + " is unlocked by decision without a reason")
                                : Stream.<String>empty(),
                        AGGREGATE_TABLES.contains(tableOf(repository))
                                ? Stream.of(gated.key() + " writes a planner aggregate table without its lock")
                                : Stream.<String>empty())
                        .flatMap(reason -> reason))
                .toList();
    }

    static Collection<JavaClass> collected(Iterable<JavaClass> classes) {
        List<JavaClass> all = new ArrayList<>();
        classes.forEach(all::add);
        return all;
    }

    static List<Class<?>> gatedRepositories(Collection<JavaClass> classes) {
        return classes.stream()
                .filter(JavaClass::isInterface)
                .filter(type -> type.isAssignableTo(Repository.class))
                .<Class<?>>map(JavaClass::reflect)
                .filter(type -> GATED_TABLES.contains(tableOf(type)))
                .sorted(Comparator.comparing(Class::getName))
                .toList();
    }

    static List<GatedMethod> methodsOf(Class<?> repository, Collection<JavaClass> classes) {
        return Arrays.stream(repository.getMethods())
                .filter(method -> !method.isSynthetic() && !method.isBridge() && !Modifier.isStatic(method.getModifiers()))
                .map(method -> new GatedMethod(repository, method, modifies(method, classes, new HashSet<>())))
                .sorted(Comparator.comparing(GatedMethod::key))
                .toList();
    }

    static boolean readsAProof(GatedMethod gated, Collection<JavaClass> classes) {
        Method method = gated.method();
        List<Parameter> proofs = proofsOf(method);
        if (proofs.isEmpty()) {
            return false;
        }
        Query query = method.getAnnotation(Query.class);
        if (query != null) {
            return proofs.stream().allMatch(proof -> query.value().contains("#" + nameOf(proof) + "."));
        }
        List<JavaCodeUnit> bodies = bodiesOf(method, classes).toList();
        return !bodies.isEmpty() && proofs.stream().allMatch(proof -> bodies.stream().allMatch(body -> body
                .getMethodCallsFromSelf().stream()
                .anyMatch(call -> call.getTargetOwner().isEquivalentTo(proof.getType()))));
    }

    private static boolean modifies(Method method, Collection<JavaClass> classes, Set<Object> visiting) {
        if (method.isAnnotationPresent(Modifying.class)) {
            return true;
        }
        if (method.isAnnotationPresent(Query.class)) {
            return false;
        }
        Class<?> declaring = method.getDeclaringClass();
        if (LOCK_ENTRY_POINTS.contains(declaring) || !visiting.add(method)) {
            return false;
        }
        if (declaring.getName().startsWith(SPRING) || (!method.isDefault() && Repository.class.isAssignableFrom(declaring))) {
            return !DERIVED_READ.matcher(method.getName()).matches();
        }
        return bodiesOf(method, classes).anyMatch(body -> reachesAWrite(body, classes, visiting));
    }

    private static Stream<JavaCodeUnit> bodiesOf(Method method, Collection<JavaClass> classes) {
        Class<?> declaring = method.getDeclaringClass();
        if (method.isDefault()) {
            return classes.stream()
                    .filter(type -> type.isEquivalentTo(declaring))
                    .flatMap(type -> type.tryGetMethod(method.getName(), method.getParameterTypes()).stream());
        }
        if (Repository.class.isAssignableFrom(declaring)) {
            return Stream.empty();
        }
        return classes.stream()
                .filter(type -> !type.isInterface() && type.isAssignableTo(declaring))
                .flatMap(type -> type.tryGetMethod(method.getName(), method.getParameterTypes()).stream());
    }

    private static boolean reachesAWrite(JavaCodeUnit body, Collection<JavaClass> classes, Set<Object> visiting) {
        if (!visiting.add(body)) {
            return false;
        }
        for (JavaMethodCall call : body.getMethodCallsFromSelf()) {
            JavaClass owner = call.getTargetOwner();
            String name = call.getName();
            if ((owner.isAssignableTo(EntityManager.class) && ENTITY_MANAGER_WRITES.contains(name))
                    || (owner.isAssignableTo(jakarta.persistence.Query.class) && name.equals("executeUpdate"))) {
                return true;
            }
            if (owner.getName().startsWith(PROJECT) && owner.isInterface() && owner.isAssignableTo(Repository.class)) {
                if (repositoryMethod(owner.reflect(), call).anyMatch(target -> modifies(target, classes, visiting))) {
                    return true;
                }
            } else if (owner.getName().startsWith(PROJECT) && call.getTarget().resolveMember().stream()
                    .anyMatch(callee -> reachesAWrite(callee, classes, visiting))) {
                return true;
            }
        }
        return false;
    }

    private static Stream<Method> repositoryMethod(Class<?> repository, JavaMethodCall call) {
        List<String> parameters = call.getTarget().getRawParameterTypes().stream().map(JavaClass::getName).toList();
        return Arrays.stream(repository.getMethods())
                .filter(method -> method.getName().equals(call.getName()))
                .filter(method -> Arrays.stream(method.getParameterTypes()).map(Class::getName).toList()
                        .equals(parameters));
    }

    private static String tableOf(Class<?> repository) {
        Class<?> entity = ResolvableType.forClass(repository).as(Repository.class).getGeneric(0).resolve();
        if (entity == null) {
            return "";
        }
        Table table = entity.getAnnotation(Table.class);
        return table == null ? entity.getSimpleName() : table.name();
    }

    private static String nameOf(Parameter parameter) {
        Param param = parameter.getAnnotation(Param.class);
        return param == null ? parameter.getName() : param.value();
    }
}
