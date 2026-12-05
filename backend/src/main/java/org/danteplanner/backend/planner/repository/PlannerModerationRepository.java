package org.danteplanner.backend.planner.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.planner.entity.PlannerModeration;
import org.danteplanner.backend.user.api.PurgeableAccount;

public interface PlannerModerationRepository extends Repository<PlannerModeration, UUID> {

    Optional<PlannerModeration> findById(UUID id);

    @Modifying
    @Query(value = "DELETE t FROM planner o STRAIGHT_JOIN planner_moderation t ON t.planner_id = o.id"
            + " WHERE o.user_id = :#{#planners.ownerId()}", nativeQuery = true)
    int deleteAllOwnedBy(@Param("planners") LockedPlanners<PurgeableAccount> planners);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlannerModeration m SET m.takenDownAt = :now "
            + "WHERE m.plannerId = :#{#planner.id()} AND m.takenDownAt IS NULL")
    int takeDown(@Param("planner") LockedPlanner planner, @Param("now") Instant now);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlannerModeration m SET m.hiddenFromRecommended = TRUE, "
            + "m.hiddenByModeratorId = :#{#moderator.userId()}, m.hiddenReason = :reason, m.hiddenAt = :at "
            + "WHERE m.plannerId = :#{#planner.id()} AND m.hiddenFromRecommended = FALSE")
    int hide(@Param("planner") LockedPlanner planner, @Param("moderator") StaffMember moderator,
            @Param("reason") String reason, @Param("at") Instant at);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlannerModeration m SET m.hiddenFromRecommended = FALSE, m.hiddenByModeratorId = NULL, "
            + "m.hiddenReason = NULL, m.hiddenAt = NULL "
            + "WHERE m.plannerId = :#{#planner.id()} AND m.hiddenFromRecommended = TRUE")
    int unhide(@Param("planner") LockedPlanner planner);
}
