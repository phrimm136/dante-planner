package org.danteplanner.backend.support;

import java.lang.reflect.Proxy;
import java.security.CodeSource;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.data.repository.Repository;

import org.danteplanner.backend.shared.lock.LockOrder;

public final class LockClauseCheck {

    static final Pattern LOCK_CLAUSE =
            Pattern.compile("(?i)\\bfor\\s+(update|share)\\b|\\block\\s+in\\s+share\\s+mode\\b");

    static final Set<String> FROZEN = Set.of();

    private static final String PROJECT = "org.danteplanner.";

    private static final String SUPPORT = "org.danteplanner.backend.support.";

    private static final String PRODUCTION_CLASSES = "/classes/java/main/";

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private LockClauseCheck() {
    }

    public static void inspect(String sql) {
        if (!issuedByATest()) {
            inspectFromProduction(sql);
        }
    }

    static void inspectFromProduction(String sql) {
        if (!LOCK_CLAUSE.matcher(sql).find() || insideTheLockOrder()) {
            return;
        }
        String site = repositoryMethod().orElse("no repository method");
        if (!FROZEN.contains(site)) {
            throw new AssertionError("a locking statement ran outside LockOrder.acquire, from " + site
                    + "; take the lock through AccountLocks or PlannerLocks: " + sql);
        }
    }

    private static boolean issuedByATest() {
        return WALKER.walk(frames -> frames
                .filter(frame -> frame.getClassName().startsWith(PROJECT))
                .filter(frame -> !frame.getClassName().startsWith(SUPPORT))
                .findFirst()
                .map(frame -> !isProduction(frame.getDeclaringClass()))
                .orElse(true));
    }

    private static boolean isProduction(Class<?> type) {
        CodeSource source = type.getProtectionDomain().getCodeSource();
        return source != null && source.getLocation().getPath().contains(PRODUCTION_CLASSES);
    }

    private static boolean insideTheLockOrder() {
        return WALKER.walk(frames -> frames.anyMatch(frame -> frame.getDeclaringClass() == LockOrder.class
                && frame.getMethodName().equals("acquire")));
    }

    private static Optional<String> repositoryMethod() {
        return WALKER.walk(frames -> frames
                .filter(frame -> Proxy.isProxyClass(frame.getDeclaringClass()))
                .flatMap(frame -> Arrays.stream(frame.getDeclaringClass().getInterfaces())
                        .filter(Repository.class::isAssignableFrom)
                        .map(repository -> repository.getName() + "." + frame.getMethodName()))
                .findFirst());
    }
}
