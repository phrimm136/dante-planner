package org.danteplanner.backend.planner.repository;

import org.springframework.data.repository.Repository;
import org.danteplanner.backend.planner.entity.PlannerSubscription;
import org.danteplanner.backend.planner.entity.PlannerSubscriptionId;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.shared.lock.UnlockedByDecision;
import java.time.Instant;
import java.util.UUID;
import java.util.Optional;

public interface PlannerSubscriptionRepository extends Repository<PlannerSubscription, PlannerSubscriptionId> {

    boolean existsById(PlannerSubscriptionId id);

    Optional<PlannerSubscription> findById(PlannerSubscriptionId id);

    boolean existsByUserIdAndPlannerIdAndEnabledTrue(Long userId, UUID plannerId);

    @Modifying
    @Query(value = "INSERT INTO planner_subscriptions (user_id, planner_id, enabled, created_at) "
            + "VALUES (:#{#member.userId()}, :plannerId, TRUE, :now) "
            + "ON DUPLICATE KEY UPDATE enabled = TRUE", nativeQuery = true)
    int subscribe(@Param("member") UnrestrictedMember member, @Param("plannerId") UUID plannerId,
            @Param("now") Instant now);

    @Modifying
    @UnlockedByDecision("a member may end their own subscription while restricted")
    @Query("UPDATE PlannerSubscription s SET s.enabled = FALSE "
            + "WHERE s.userId = :userId AND s.plannerId = :plannerId")
    int unsubscribe(@Param("userId") Long userId, @Param("plannerId") UUID plannerId);

    @Modifying
    @Query(value = "INSERT IGNORE INTO planner_subscriptions (user_id, planner_id, enabled, created_at) "
            + "VALUES (:#{#owner.userId()}, :#{#planner.id()}, TRUE, :now)", nativeQuery = true)
    int insertIfAbsent(@Param("planner") LockedPlanner planner, @Param("owner") UnrestrictedMember owner,
            @Param("now") Instant now);
}
