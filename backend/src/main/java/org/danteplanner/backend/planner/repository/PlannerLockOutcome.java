package org.danteplanner.backend.planner.repository;

import org.danteplanner.backend.shared.failure.CommandOutcome;

public sealed interface PlannerLockOutcome extends CommandOutcome {

    record Locked(LockedPlanner planner) implements PlannerLockOutcome {
    }

    record Absent() implements PlannerLockOutcome {
    }
}
