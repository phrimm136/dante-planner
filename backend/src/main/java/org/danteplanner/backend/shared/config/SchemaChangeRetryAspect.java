package org.danteplanner.backend.shared.config;

import java.sql.SQLException;
import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryListener;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.core.retry.Retryable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.jspecify.annotations.Nullable;

@Aspect
@Component
@Order(SchemaChangeRetryAspect.ORDER)
public class SchemaChangeRetryAspect {

    public static final int ORDER = Ordered.LOWEST_PRECEDENCE - 2;

    static final String RETRIES = "read.schema_change.retries";
    static final String OUTCOME_TAG = "outcome";
    static final String ANSWERED = "answered";
    static final String FAILED = "failed";

    private static final int ER_TABLE_DEF_CHANGED = 1412;
    private static final long ONE_RETRY = 1;

    enum Attempts {
        RETRY_ONCE,
        SINGLE;

        static Attempts of(boolean readOnly, boolean transactionActive) {
            return readOnly && !transactionActive ? RETRY_ONCE : SINGLE;
        }
    }

    enum ReadFailure {
        TABLE_DEFINITION_CHANGED,
        OTHER;

        static ReadFailure of(Throwable failure) {
            Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Throwable link = failure; link != null && visited.add(link); link = link.getCause()) {
                if (link instanceof SQLException sql && sql.getErrorCode() == ER_TABLE_DEF_CHANGED) {
                    return TABLE_DEFINITION_CHANGED;
                }
            }
            return OTHER;
        }
    }

    private final RetryTemplate retryTemplate;

    public SchemaChangeRetryAspect(MeterRegistry meterRegistry) {
        retryTemplate = new RetryTemplate(RetryPolicy.builder()
                .maxRetries(ONE_RETRY)
                .delay(Duration.ZERO)
                .predicate(failure -> ReadFailure.of(failure) == ReadFailure.TABLE_DEFINITION_CHANGED)
                .build());
        retryTemplate.setRetryListener(new RetryCounts(
                Counter.builder(RETRIES).tag(OUTCOME_TAG, ANSWERED).register(meterRegistry),
                Counter.builder(RETRIES).tag(OUTCOME_TAG, FAILED).register(meterRegistry)));
    }

    @Around("@annotation(transactional)")
    public Object read(ProceedingJoinPoint joinPoint, Transactional transactional) throws Throwable {
        return switch (Attempts.of(transactional.readOnly(),
                TransactionSynchronizationManager.isActualTransactionActive())) {
            case SINGLE -> joinPoint.proceed();
            case RETRY_ONCE -> {
                try {
                    yield retryTemplate.execute(joinPoint::proceed);
                } catch (RetryException exhausted) {
                    throw exhausted.getCause();
                }
            }
        };
    }

    private record RetryCounts(Counter answered, Counter failed) implements RetryListener {

        @Override
        public void onRetrySuccess(RetryPolicy retryPolicy, Retryable<?> retryable, @Nullable Object result) {
            answered.increment();
        }

        @Override
        public void onRetryFailure(RetryPolicy retryPolicy, Retryable<?> retryable, Throwable throwable) {
            failed.increment();
        }
    }
}
