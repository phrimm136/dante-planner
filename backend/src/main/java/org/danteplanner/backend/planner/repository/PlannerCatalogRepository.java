package org.danteplanner.backend.planner.repository;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.planner.entity.PlannerCatalog;
import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableAccount;

public interface PlannerCatalogRepository
        extends Repository<PlannerCatalog, UUID>, PlannerCatalogPages, PlannerCatalogWrites {

    Optional<PlannerCatalog> findById(UUID id);

    boolean existsById(UUID id);

    List<PlannerCatalog> findAllById(Iterable<UUID> ids);

    @Modifying
    @Query(value = RecommendedSql.REFRESH_RECOMMENDED, nativeQuery = true)
    int refreshRecommended(@Param("planner") LockedPlanner planner, @Param("threshold") int threshold);

    @Modifying
    @Query("UPDATE PlannerCatalog c SET c.title = :title, c.category = :category, c.selectedKeywords = :keywords "
            + "WHERE c.plannerId = :#{#planner.id()}")
    void copyScalars(@Param("planner") LockedPlanner planner, @Param("title") String title,
            @Param("category") String category, @Param("keywords") Set<String> keywords);

    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM PlannerCatalog c WHERE c.plannerId = :#{#planner.id()}")
    int deleteByPlannerId(@Param("planner") LockedPlanner planner);

    @Modifying
    @Query(value = "DELETE t FROM planner o STRAIGHT_JOIN planner_catalog t ON t.planner_id = o.id"
            + " WHERE o.user_id = :#{#planners.ownerId()}", nativeQuery = true)
    int deleteAllOwnedBy(@Param("planners") LockedPlanners<PurgeableAccount> planners);

    @Modifying
    @Query(value = "DELETE FROM planner_catalog "
            + "WHERE planner_id IN (SELECT p.id FROM planner p WHERE p.user_id = :#{#planners.ownerId()})",
            nativeQuery = true)
    int withdrawAllOwnedBy(@Param("planners") LockedPlanners<OwnedAccount> planners);

    @Modifying
    @Query(value = RecommendedSql.RESTORE_ALL_OWNED_BY, nativeQuery = true)
    int restoreAllOwnedBy(@Param("planners") LockedPlanners<DeactivatedAccount> planners,
            @Param("threshold") int threshold);
}
