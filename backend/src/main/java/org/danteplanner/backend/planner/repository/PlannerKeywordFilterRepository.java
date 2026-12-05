package org.danteplanner.backend.planner.repository;

import org.springframework.data.repository.Repository;
import org.danteplanner.backend.planner.entity.PlannerKeywordFilter;
import org.danteplanner.backend.planner.entity.PlannerKeywordFilterId;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.user.api.PurgeableAccount;
import java.util.List;
import java.util.Optional;

public interface PlannerKeywordFilterRepository
        extends Repository<PlannerKeywordFilter, PlannerKeywordFilterId> {

    Optional<PlannerKeywordFilter> findById(PlannerKeywordFilterId id);

    List<PlannerKeywordFilter> findAll();

    boolean existsById(PlannerKeywordFilterId id);

    /**
     * Bulk DML on purpose: its current read clears rows committed by a
     * concurrent rebuild that a derived delete's snapshot SELECT would miss.
     */
    @Modifying
    @Query("DELETE FROM PlannerKeywordFilter f WHERE f.plannerId = :#{#planner.id()}")
    void deleteByPlannerId(@Param("planner") LockedPlanner planner);

    @Modifying
    @Query(value = "DELETE t FROM planner o STRAIGHT_JOIN planner_keyword_filter t ON t.planner_id = o.id"
            + " WHERE o.user_id = :#{#planners.ownerId()}", nativeQuery = true)
    int deleteAllOwnedBy(@Param("planners") LockedPlanners<PurgeableAccount> planners);
}
