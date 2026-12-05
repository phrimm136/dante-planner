package org.danteplanner.backend.planner.repository;

import org.springframework.data.repository.Repository;
import org.danteplanner.backend.planner.entity.PlannerEntityFilter;
import org.danteplanner.backend.planner.entity.PlannerEntityFilterId;
import org.danteplanner.backend.planner.entity.PlannerType;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.user.api.PurgeableAccount;
import java.util.Optional;
import java.util.UUID;
import java.util.List;

public interface PlannerEntityFilterRepository
        extends Repository<PlannerEntityFilter, PlannerEntityFilterId> {

    List<PlannerEntityFilter> findAll();

    boolean existsById(PlannerEntityFilterId id);

    long count();

    Optional<PlannerEntityFilter> findById(PlannerEntityFilterId id);

    /**
     * Bulk DML on purpose: its current read clears rows committed by a
     * concurrent rebuild that a derived delete's snapshot SELECT would miss.
     */
    @Modifying
    @Query("DELETE FROM PlannerEntityFilter f WHERE f.plannerId = :#{#planner.id()}")
    void deleteByPlannerId(@Param("planner") LockedPlanner planner);

    @Modifying
    @Query(value = "DELETE t FROM planner o STRAIGHT_JOIN planner_entity_filter t ON t.planner_id = o.id"
            + " WHERE o.user_id = :#{#planners.ownerId()}", nativeQuery = true)
    int deleteAllOwnedBy(@Param("planners") LockedPlanners<PurgeableAccount> planners);

    interface FloorScopeRow {
        PlannerType getPlannerType();

        String getCategory();
    }

    @Query(value = "SELECT p.planner_type AS plannerType, c.category AS category"
            + " FROM planner_content c JOIN planner p ON p.id = c.planner_id"
            + " WHERE c.planner_id = :plannerId", nativeQuery = true)
    Optional<FloorScopeRow> floorScopeOf(@Param("plannerId") UUID plannerId);

    @Modifying
    @Query(value = "CALL rebuild_planner_filters_scoped(:#{#planner.id()}, :floorCount)", nativeQuery = true)
    void rebuildPlannerFilters(@Param("planner") LockedPlanner planner, @Param("floorCount") int floorCount);
}
