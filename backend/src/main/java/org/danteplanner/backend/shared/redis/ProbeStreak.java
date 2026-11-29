package org.danteplanner.backend.shared.redis;

record ProbeStreak(int failureThreshold, int consecutiveFailures) {

    enum Transition {
        NONE,
        OPEN,
        CLOSE
    }

    record Step(ProbeStreak next, Transition transition) {
    }

    ProbeStreak(int failureThreshold) {
        this(failureThreshold, 0);
    }

    Step atStartup(ReplyOutcome reply) {
        return switch (reply) {
            case ANSWERED -> new Step(this, Transition.NONE);
            case SILENT -> new Step(new ProbeStreak(failureThreshold, failureThreshold), Transition.OPEN);
        };
    }

    Step after(ReplyOutcome reply) {
        return switch (reply) {
            case ANSWERED -> new Step(new ProbeStreak(failureThreshold), isOpen() ? Transition.CLOSE : Transition.NONE);
            case SILENT -> {
                ProbeStreak next = new ProbeStreak(failureThreshold, consecutiveFailures + 1);
                yield new Step(next, !isOpen() && next.isOpen() ? Transition.OPEN : Transition.NONE);
            }
        };
    }

    private boolean isOpen() {
        return consecutiveFailures >= failureThreshold;
    }
}
