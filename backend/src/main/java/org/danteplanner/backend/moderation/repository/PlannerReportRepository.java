package org.danteplanner.backend.moderation.repository;

import org.springframework.data.repository.Repository;
import org.danteplanner.backend.moderation.entity.PlannerReport;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.user.api.PurgeableAccount;

import java.util.UUID;

public interface PlannerReportRepository extends Repository<PlannerReport, Long>, PlannerReportInserts {

    boolean existsByUserIdAndPlannerId(Long userId, UUID plannerId);

    long countByPlannerId(UUID plannerId);

    /**
     * Hard-delete sweep by owner (user account deletion): reports carry a no-action FK to the
     * planner core, so they must go before the core cascade.
     */
    @Modifying
    @Query(value = "DELETE r FROM planner o STRAIGHT_JOIN planner_reports r ON r.planner_id = o.id"
            + " WHERE o.user_id = :#{#purged.userId()}", nativeQuery = true)
    int deleteAllOnPlannersOf(@Param("purged") PurgeableAccount purged);
}
