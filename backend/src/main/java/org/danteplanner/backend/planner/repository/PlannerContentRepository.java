package org.danteplanner.backend.planner.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.planner.entity.PlannerContent;
import org.danteplanner.backend.user.api.PurgeableAccount;

public interface PlannerContentRepository extends Repository<PlannerContent, UUID> {

    Optional<PlannerContent> findById(UUID id);

    String REPLACE = """
            UPDATE PlannerContent c SET
                c.title = :#{#write.title()},
                c.status = :#{#write.status()},
                c.category = :#{#write.category()},
                c.selectedKeywords = :#{#write.keywords()},
                c.content = :#{#write.json()},
                c.contentSchemaVersion = :#{#write.schemaVersion()},
                c.gameContentVersion = :#{#write.gameContentVersion()},
                c.deviceId = :#{#write.device().columnValue()},
                c.syncVersion = :#{#write.syncVersion()},
                c.lastModifiedAt = :#{#write.savedAt()}
            WHERE c.plannerId = :#{#planner.id()} AND c.syncVersion = :readVersion AND c.deletedAt IS NULL
            """;

    @Modifying
    @Query(value = "DELETE t FROM planner o STRAIGHT_JOIN planner_content t ON t.planner_id = o.id"
            + " WHERE o.user_id = :#{#planners.ownerId()}", nativeQuery = true)
    int deleteAllOwnedBy(@Param("planners") LockedPlanners<PurgeableAccount> planners);

    @Modifying(flushAutomatically = true)
    @Query(REPLACE)
    int replaceAtVersion(@Param("planner") LockedPlanner planner, @Param("readVersion") long readVersion,
            @Param("write") ContentWrite write);

    @Modifying(flushAutomatically = true)
    @Query(REPLACE + " AND EXISTS (SELECT p.id FROM Planner p WHERE p.id = c.plannerId"
            + " AND p.userId = :#{#owner.userId()})")
    int replacePublishedAtVersion(@Param("planner") LockedPlanner planner, @Param("owner") UnrestrictedMember owner,
            @Param("readVersion") long readVersion, @Param("write") ContentWrite write);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlannerContent c SET c.content = :json, c.lastModifiedAt = :now "
            + "WHERE c.plannerId = :#{#planner.id()} AND c.syncVersion = :readVersion AND c.deletedAt IS NULL")
    int migrateContent(@Param("planner") LockedPlanner planner, @Param("readVersion") long readVersion,
            @Param("json") String json, @Param("now") Instant now);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlannerContent c SET c.deletedAt = :now, c.lastModifiedAt = :now "
            + "WHERE c.plannerId = :#{#planner.id()} AND c.deletedAt IS NULL")
    int markDeleted(@Param("planner") LockedPlanner planner, @Param("now") Instant now);
}
