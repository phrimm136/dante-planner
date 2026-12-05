package org.danteplanner.backend.shared.freshness;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.transaction.annotation.Transactional;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;

import org.danteplanner.backend.shared.config.ReadSourceSelector;
import org.danteplanner.backend.shared.security.SpringContextAdapter;

@Aspect
@Order(Ordered.LOWEST_PRECEDENCE - 1)
public class FreshnessReadAspect {

    private final FreshnessReadGuard guard;

    public FreshnessReadAspect(FreshnessReadGuard guard) {
        this.guard = guard;
    }

    @Around("execution(org.danteplanner.backend.shared.freshness.ScopedRead *(..)) && @annotation(transactional)")
    public Object read(ProceedingJoinPoint joinPoint, Transactional transactional) throws Throwable {
        return switch (SpringContextAdapter.readBoundary(transactional)) {
            case JOINS_OR_WRITES -> joinPoint.proceed();
            case OPENS_READ -> {
                try {
                    yield guard.read(() -> (ScopedRead<?>) joinPoint.proceed());
                } finally {
                    switch (FreshnessDeclarations.window()) {
                        case FreshnessDeclarations.Window.Closed closed -> ReadSourceSelector.clearSkips();
                        case FreshnessDeclarations.Window.Open open -> { }
                    }
                }
            }
        };
    }
}
