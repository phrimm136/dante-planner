package org.danteplanner.backend.moderation.api;

import org.danteplanner.backend.shared.failure.CommandOutcome;

public sealed interface PlannerModerationOutcome extends CommandOutcome {

    record Applied(ModeratedPlanner planner) implements PlannerModerationOutcome {
    }

    record AlreadyInState(ModeratedPlanner planner) implements PlannerModerationOutcome {
    }
}
