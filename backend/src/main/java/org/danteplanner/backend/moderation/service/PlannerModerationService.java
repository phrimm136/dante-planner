package org.danteplanner.backend.moderation.service;

import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import org.danteplanner.backend.moderation.api.ModeratedPlanner;
import org.danteplanner.backend.moderation.api.ModerationActionType;
import org.danteplanner.backend.moderation.api.ModerationTargetType;
import org.danteplanner.backend.moderation.api.PlannerModerationOutcome;
import org.danteplanner.backend.moderation.api.PlannerModerationTarget;
import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.moderation.dto.HidePlannerRequest;
import org.danteplanner.backend.moderation.dto.ModerationResponse;

/**
 * Moderator control over a planner's public visibility: takedown, unpublish, and the
 * recommended-list hide flag.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlannerModerationService {

    private final PlannerModerationTarget plannerTarget;
    private final ModerationAuditService auditService;
    private final ModerationPolicy moderationPolicy;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ModeratedPlanner deletePlanner(Long actorId, UUID plannerId, String reason) {
        StaffMember moderator = moderationPolicy.requireActor(actorId, ModerationActionType.DELETE_PLANNER);
        return switch (plannerTarget.takeDown(moderator, plannerId)) {
            case PlannerModerationOutcome.Applied(ModeratedPlanner planner) -> {
                auditService.record(moderator, plannerId.toString(),
                        ModerationActionType.DELETE_PLANNER, ModerationTargetType.PLANNER, reason);
                log.info("Planner {} taken down by moderator {} with reason: {}", plannerId, actorId, reason);
                yield planner;
            }
            case PlannerModerationOutcome.AlreadyInState(ModeratedPlanner planner) -> {
                log.info("Moderator {} repeated the takedown of planner {}", actorId, plannerId);
                yield planner;
            }
        };
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ModeratedPlanner unpublishPlanner(Long actorId, UUID plannerId) {
        StaffMember moderator = moderationPolicy.requireActor(actorId, ModerationActionType.UNPUBLISH_PLANNER);
        return switch (plannerTarget.unpublish(moderator, plannerId)) {
            case PlannerModerationOutcome.Applied(ModeratedPlanner planner) -> {
                auditService.record(moderator, plannerId.toString(),
                        ModerationActionType.UNPUBLISH_PLANNER, ModerationTargetType.PLANNER);
                log.info("Planner {} unpublished by moderator {}", plannerId, actorId);
                yield planner;
            }
            case PlannerModerationOutcome.AlreadyInState(ModeratedPlanner planner) -> {
                log.info("Moderator {} unpublished planner {}, which was not published", actorId, plannerId);
                yield planner;
            }
        };
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ModerationResponse hideFromRecommended(UUID plannerId, Long moderatorId, HidePlannerRequest request) {
        StaffMember moderator = moderationPolicy.requireActor(moderatorId,
                ModerationActionType.HIDE_FROM_RECOMMENDED);
        return describe(switch (plannerTarget.hideFromRecommended(moderator, plannerId, request.reason())) {
            case PlannerModerationOutcome.Applied(ModeratedPlanner planner) -> {
                auditService.record(moderator, plannerId.toString(),
                        ModerationActionType.HIDE_FROM_RECOMMENDED, ModerationTargetType.PLANNER,
                        request.reason());
                log.info("Planner {} hidden from recommended by moderator {} with reason: {}",
                        plannerId, moderatorId, request.reason());
                yield planner;
            }
            case PlannerModerationOutcome.AlreadyInState(ModeratedPlanner planner) -> {
                log.info("Moderator {} hid planner {}, which was already hidden", moderatorId, plannerId);
                yield planner;
            }
        });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ModerationResponse unhideFromRecommended(UUID plannerId, Long moderatorId) {
        StaffMember moderator = moderationPolicy.requireActor(moderatorId,
                ModerationActionType.UNHIDE_FROM_RECOMMENDED);
        return describe(switch (plannerTarget.unhideFromRecommended(moderator, plannerId)) {
            case PlannerModerationOutcome.Applied(ModeratedPlanner planner) -> {
                auditService.record(moderator, plannerId.toString(),
                        ModerationActionType.UNHIDE_FROM_RECOMMENDED, ModerationTargetType.PLANNER);
                log.info("Planner {} unhidden from recommended by moderator {}", plannerId, moderatorId);
                yield planner;
            }
            case PlannerModerationOutcome.AlreadyInState(ModeratedPlanner planner) -> {
                log.info("Moderator {} unhid planner {}, which was not hidden", moderatorId, plannerId);
                yield planner;
            }
        });
    }

    private ModerationResponse describe(ModeratedPlanner planner) {
        return ModerationResponse.from(planner, plannerTarget.upvoteCount(planner.id()));
    }
}
