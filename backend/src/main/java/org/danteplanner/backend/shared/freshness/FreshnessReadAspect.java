package org.danteplanner.backend.shared.freshness;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;

import org.danteplanner.backend.shared.config.ReadSourceSelector;

@Aspect
@Order(Ordered.LOWEST_PRECEDENCE - 1)
public class FreshnessReadAspect {

    enum FreshnessRoute {
        GUARDED,
        DIRECT;

        static FreshnessRoute of(boolean readOnly, boolean transactionActive) {
            return readOnly && !transactionActive ? GUARDED : DIRECT;
        }
    }

    private final FreshnessReadGuard guard;

    public FreshnessReadAspect(FreshnessReadGuard guard) {
        this.guard = guard;
    }

    @Around("execution(org.danteplanner.backend.shared.freshness.ScopedRead *(..)) && @annotation(transactional)")
    public Object read(ProceedingJoinPoint joinPoint, Transactional transactional) throws Throwable {
        return switch (FreshnessRoute.of(transactional.readOnly(),
                TransactionSynchronizationManager.isActualTransactionActive())) {
            case DIRECT -> joinPoint.proceed();
            case GUARDED -> {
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
