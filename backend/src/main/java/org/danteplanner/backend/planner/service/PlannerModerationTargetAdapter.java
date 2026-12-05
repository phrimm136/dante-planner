package org.danteplanner.backend.planner.service;

import java.util.UUID;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import org.danteplanner.backend.moderation.api.PlannerModerationOutcome;
import org.danteplanner.backend.moderation.api.PlannerModerationTarget;
import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.moderation.api.VisiblePlanner;

@Service
@RequiredArgsConstructor
public class PlannerModerationTargetAdapter implements PlannerModerationTarget {

    private final PlannerPublishingService plannerPublishingService;
    private final PlannerAccessGuard accessGuard;

    @Override
    public VisiblePlanner requirePublished(UUID plannerId) {
        return new VisiblePlanner(accessGuard.checkPublished(plannerId).value());
    }

    @Override
    public PlannerModerationOutcome takeDown(StaffMember moderator, UUID plannerId) {
        return plannerPublishingService.withdrawFromPublicView(moderator, plannerId, new ModeratorAction.TakeDown());
    }

    @Override
    public PlannerModerationOutcome unpublish(StaffMember moderator, UUID plannerId) {
        return plannerPublishingService.withdrawFromPublicView(moderator, plannerId, new ModeratorAction.Unpublish());
    }

    @Override
    public PlannerModerationOutcome hideFromRecommended(StaffMember moderator, UUID plannerId, String reason) {
        return plannerPublishingService.changeRecommendedListing(moderator, plannerId,
                new ModeratorAction.Hide(reason));
    }

    @Override
    public PlannerModerationOutcome unhideFromRecommended(StaffMember moderator, UUID plannerId) {
        return plannerPublishingService.changeRecommendedListing(moderator, plannerId, new ModeratorAction.Unhide());
    }

    @Override
    public int upvoteCount(UUID plannerId) {
        return plannerPublishingService.upvoteCount(plannerId);
    }
}
