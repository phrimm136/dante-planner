package org.danteplanner.backend.planner.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.planner.entity.PlannerPublication;
import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.user.api.PurgeableAccount;

public interface PlannerPublicationRepository extends Repository<PlannerPublication, UUID> {

    Optional<PlannerPublication> findById(UUID id);

    String NO_TAKEDOWN = "NOT EXISTS (SELECT m.plannerId FROM PlannerModeration m "
            + "WHERE m.plannerId = :#{#planner.id()} AND m.takenDownAt IS NOT NULL)";

    String BY_OWNER = "EXISTS (SELECT o.id FROM Planner o WHERE o.id = :#{#planner.id()} "
            + "AND o.userId = :#{#owner.userId()})";

    @Modifying
    @Query(value = "DELETE t FROM planner o STRAIGHT_JOIN planner_publication t ON t.planner_id = o.id"
            + " WHERE o.user_id = :#{#planners.ownerId()}", nativeQuery = true)
    int deleteAllOwnedBy(@Param("planners") LockedPlanners<PurgeableAccount> planners);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlannerPublication p SET p.published = TRUE, p.firstPublishedAt = :now "
            + "WHERE p.plannerId = :#{#planner.id()} AND p.published = FALSE AND p.firstPublishedAt IS NULL "
            + "AND " + NO_TAKEDOWN + " AND " + BY_OWNER)
    int publishFirst(@Param("planner") LockedPlanner planner, @Param("owner") UnrestrictedMember owner,
            @Param("now") Instant now);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlannerPublication p SET p.published = TRUE "
            + "WHERE p.plannerId = :#{#planner.id()} AND p.published = FALSE AND p.firstPublishedAt IS NOT NULL "
            + "AND " + NO_TAKEDOWN + " AND " + BY_OWNER)
    int republish(@Param("planner") LockedPlanner planner, @Param("owner") UnrestrictedMember owner);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlannerPublication p SET p.published = FALSE "
            + "WHERE p.plannerId = :#{#planner.id()} AND p.published = TRUE")
    int unpublish(@Param("planner") LockedPlanner planner);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlannerPublication p SET p.ownerNotifications = :setting "
            + "WHERE p.plannerId = :#{#planner.id()}")
    int setOwnerNotifications(@Param("planner") LockedPlanner planner, @Param("setting") NotificationSetting setting);
}
