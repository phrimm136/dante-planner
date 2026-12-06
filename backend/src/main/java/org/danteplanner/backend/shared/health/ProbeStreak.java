package org.danteplanner.backend.shared.health;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

public record ProbeStreak(int failureThreshold, int consecutiveFailures) {

    public enum Transition {
        NONE,
        OPEN,
        CLOSE
    }

    public record Step(ProbeStreak next, Transition transition) {
    }

    public ProbeStreak(int failureThreshold) {
        this(failureThreshold, 0);
    }

    public Step atStartup(ReplyOutcome reply) {
        return switch (reply) {
            case ANSWERED -> new Step(this, Transition.NONE);
            case SILENT -> new Step(new ProbeStreak(failureThreshold, failureThreshold), Transition.OPEN);
        };
    }

    public Step after(ReplyOutcome reply, CircuitBreaker.State breaker) {
        return switch (reply) {
            case ANSWERED -> new Step(new ProbeStreak(failureThreshold),
                    breaker == CircuitBreaker.State.CLOSED ? Transition.NONE : Transition.CLOSE);
            case SILENT -> {
                ProbeStreak next = new ProbeStreak(failureThreshold, consecutiveFailures + 1);
                yield new Step(next, next.impliedState() == CircuitBreaker.State.OPEN
                        && breaker != CircuitBreaker.State.OPEN ? Transition.OPEN : Transition.NONE);
            }
        };
    }

    public CircuitBreaker.State impliedState() {
        return consecutiveFailures >= failureThreshold ? CircuitBreaker.State.OPEN : CircuitBreaker.State.CLOSED;
    }
}
