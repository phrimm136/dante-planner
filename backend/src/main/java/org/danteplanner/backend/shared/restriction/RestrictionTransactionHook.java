package org.danteplanner.backend.shared.restriction;

import java.util.Objects;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.ConfigurableTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.web.method.HandlerMethod;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.shared.failure.OnUndeclared;
import org.danteplanner.backend.shared.security.SpringContextAdapter;

@Component
@Slf4j
public class RestrictionTransactionHook implements TransactionExecutionListener, SmartInitializingSingleton {

    static final String UNDECIDED_COUNTER = "restriction.undecided";

    private final ObjectProvider<PlatformTransactionManager> transactionManager;
    private final Counter undecidedCounter;
    private final OnUndeclared onUndecided;

    public RestrictionTransactionHook(
            ObjectProvider<PlatformTransactionManager> transactionManager,
            MeterRegistry meterRegistry,
            @Value("${restriction.on-undecided}") OnUndeclared onUndecided) {
        this.transactionManager = transactionManager;
        this.undecidedCounter = Counter.builder(UNDECIDED_COUNTER).register(meterRegistry);
        this.onUndecided = Objects.requireNonNull(onUndecided, "restriction.on-undecided");
    }

    public static void record(Clearance clearance) {
        switch (duty().after(clearance)) {
            case RestrictionDuty.Cleared cleared ->
                    SpringContextAdapter.storeRequestValue(RestrictionDuty.DUTY_ATTRIBUTE, cleared);
            case RestrictionDuty.CheckDue due -> { }
            case RestrictionDuty.DecisionDue due -> { }
            case RestrictionDuty.Discharged discharged -> { }
        }
    }

    @Override
    public void afterSingletonsInstantiated() {
        PlatformTransactionManager manager = transactionManager.getObject();
        if (!(manager instanceof ConfigurableTransactionManager configurable)) {
            throw new IllegalStateException("Restriction checks need a transaction manager that accepts execution "
                    + "listeners, but " + manager.getClass().getName() + " does not");
        }
        if (!configurable.getTransactionExecutionListeners().contains(this)) {
            configurable.addListener(this);
        }
    }

    @Override
    public void beforeCommit(TransactionExecution transaction) {
        TransactionMode mode = TransactionMode.of(transaction.isReadOnly());
        switch (CommitDecision.of(mode, duty())) {
            case CommitDecision.Refuse refuse ->
                    throw new IllegalStateException(breach(refuse.handler(), refuse.breach()));
            case CommitDecision.Report report -> reportUndecided(breach(report.handler(), report.breach()));
            case CommitDecision.Pass pass -> { }
        }
    }

    private static String breach(HandlerMethod handler, String breach) {
        return handler.getBeanType().getSimpleName() + "." + handler.getMethod().getName() + " is " + breach;
    }

    private void reportUndecided(String message) {
        switch (onUndecided) {
            case FAIL -> throw new IllegalStateException(message);
            case COUNT -> {
                undecidedCounter.increment();
                log.warn(message);
            }
        }
    }

    private static RestrictionDuty duty() {
        return SpringContextAdapter.requestValue(RestrictionDuty.DUTY_ATTRIBUTE, RestrictionDuty.class,
                new RestrictionDuty.Discharged());
    }

    private enum TransactionMode {
        READ_ONLY,
        READ_WRITE;

        private static TransactionMode of(boolean readOnly) {
            return readOnly ? READ_ONLY : READ_WRITE;
        }
    }

    private sealed interface CommitDecision {

        record Refuse(HandlerMethod handler, String breach) implements CommitDecision {
        }

        record Report(HandlerMethod handler, String breach) implements CommitDecision {
        }

        record Pass() implements CommitDecision {
        }

        private static CommitDecision of(TransactionMode mode, RestrictionDuty duty) {
            return switch (mode) {
                case READ_ONLY -> new Pass();
                case READ_WRITE -> switch (duty) {
                    case RestrictionDuty.CheckDue due -> new Refuse(due.handler(), "@Restricted but committed a write"
                            + " without clearing member " + due.userId() + " through RestrictionCheck.clear");
                    case RestrictionDuty.DecisionDue due -> new Report(due.handler(), "@RestrictedByState but committed"
                            + " a write without calling RestrictionCheck.clear for its member or RestrictionCheck.record"
                            + " for a private write");
                    case RestrictionDuty.Discharged discharged -> new Pass();
                    case RestrictionDuty.Cleared cleared -> new Pass();
                };
            };
        }
    }
}
