package org.danteplanner.backend.moderation.api;

import java.util.UUID;

public interface PlannerModerationTarget {

    VisiblePlanner requirePublished(UUID plannerId);

    PlannerModerationOutcome takeDown(StaffMember moderator, UUID plannerId);

    PlannerModerationOutcome unpublish(StaffMember moderator, UUID plannerId);

    PlannerModerationOutcome hideFromRecommended(StaffMember moderator, UUID plannerId, String reason);

    PlannerModerationOutcome unhideFromRecommended(StaffMember moderator, UUID plannerId);

    int upvoteCount(UUID plannerId);
}
