package org.danteplanner.backend.planner.repository;


import org.springframework.data.repository.Repository;
import org.danteplanner.backend.planner.api.PlannerNotificationTarget;
import org.danteplanner.backend.planner.api.PlannerThread;
import org.danteplanner.backend.planner.dto.PlannerCoreInfo;
import org.danteplanner.backend.planner.entity.Planner;
import org.danteplanner.backend.planner.entity.PlannerType;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.springframework.data.jpa.repository.Modifying;
import java.time.Instant;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PlannerRepository extends Repository<Planner, UUID>, PlannerAggregateInserts, PlannerLocks {

    boolean existsById(UUID id);

    String CONTENT_JOIN = "JOIN PlannerContent c ON c.plannerId = p.id ";

    String PUBLICATION_JOIN = "JOIN PlannerPublication pub ON pub.plannerId = p.id ";

    String AGGREGATE_LOAD = "SELECT " + StoredPlanner.SELECT + " " + StoredPlanner.JOINS;

    String AUTHORED_LOAD = "SELECT new org.danteplanner.backend.planner.repository.PublishedPlannerRow("
            + StoredPlanner.SELECT + ", a, " + VisibilitySql.VISIBILITY + ") " + StoredPlanner.JOINS
            + "JOIN UserProfile a ON a.id = p.userId ";

    @Query(value = "SELECT p.id AS id, c.title AS title, c.category AS category, "
            + "p.plannerType AS plannerType, c.status AS status, c.syncVersion AS syncVersion, "
            + "c.lastModifiedAt AS lastModifiedAt, c.deletedAt AS deletedAt "
            + "FROM Planner p JOIN PlannerContent c ON c.plannerId = p.id "
            + "WHERE p.userId = :userId AND c.deletedAt IS NULL "
            + "ORDER BY c.lastModifiedAt DESC",
            countQuery = "SELECT COUNT(p) FROM Planner p JOIN PlannerContent c ON c.plannerId = p.id "
            + "WHERE p.userId = :userId AND c.deletedAt IS NULL")
    Page<PlannerSummaryRow> findOwnerSummaries(@Param("userId") Long userId, Pageable pageable);

    @Query(value = "SELECT p.id AS id, c.title AS title, c.category AS category, "
            + "p.plannerType AS plannerType, c.status AS status, c.syncVersion AS syncVersion, "
            + "c.lastModifiedAt AS lastModifiedAt, c.deletedAt AS deletedAt "
            + "FROM Planner p JOIN PlannerContent c ON c.plannerId = p.id "
            + "WHERE p.userId = :userId "
            + "ORDER BY c.lastModifiedAt DESC",
            countQuery = "SELECT COUNT(p) FROM Planner p JOIN PlannerContent c ON c.plannerId = p.id "
            + "WHERE p.userId = :userId")
    Page<PlannerSummaryRow> findOwnerSummariesIncludingDeleted(
            @Param("userId") Long userId, Pageable pageable);

    @Query(AGGREGATE_LOAD + "WHERE p.id = :id AND p.userId = :userId AND c.deletedAt IS NULL")
    Optional<StoredPlanner> findAggregateForOwner(@Param("id") UUID id, @Param("userId") Long userId);

    @Query(AGGREGATE_LOAD + "WHERE p.id IN :ids AND p.userId = :userId AND c.deletedAt IS NULL")
    List<StoredPlanner> findAggregatesForOwner(@Param("ids") Collection<UUID> ids,
            @Param("userId") Long userId);

    @Query(AGGREGATE_LOAD + "WHERE p.id = :id AND c.deletedAt IS NULL")
    Optional<StoredPlanner> findAggregate(@Param("id") UUID id);

    @Query(AUTHORED_LOAD + "WHERE p.id = :id AND pub.published = TRUE AND c.deletedAt IS NULL "
            + "AND a.deletedAt IS NULL")
    Optional<PublishedPlannerRow> findPublishedAggregate(@Param("id") UUID id);

    @Query(AUTHORED_LOAD + "WHERE p.id = :id AND c.deletedAt IS NULL")
    Optional<PublishedPlannerRow> findAggregateWithAuthor(@Param("id") UUID id);

    @Query("SELECT new org.danteplanner.backend.planner.api.PlannerThread(p.id, p.userId, "
            + VisibilitySql.VISIBILITY + ") FROM Planner p " + CONTENT_JOIN + PUBLICATION_JOIN
            + "JOIN UserProfile a ON a.id = p.userId WHERE p.id = :id AND c.deletedAt IS NULL")
    Optional<PlannerThread> findThread(@Param("id") UUID id);

    @Query("SELECT new org.danteplanner.backend.planner.api.PlannerNotificationTarget("
            + "p.id, c.title, p.userId, pub.ownerNotifications) FROM Planner p " + CONTENT_JOIN
            + PUBLICATION_JOIN + "WHERE p.id = :id AND c.deletedAt IS NULL")
    Optional<PlannerNotificationTarget> findNotificationTarget(@Param("id") UUID id);

    @Query("SELECT COUNT(p) FROM Planner p " + CONTENT_JOIN
            + "WHERE p.userId = :#{#owner.userId()} AND c.deletedAt IS NULL")
    long countActiveOwnedBy(@Param("owner") OwnedAccount owner);

    @Query("SELECT COUNT(p) > 0 FROM Planner p " + CONTENT_JOIN + PUBLICATION_JOIN
            + "JOIN UserProfile a ON a.id = p.userId "
            + "WHERE p.id = :id AND pub.published = TRUE AND c.deletedAt IS NULL AND a.deletedAt IS NULL")
    boolean existsPublishedById(@Param("id") UUID id);

    @Query("SELECT p.id FROM Planner p " + CONTENT_JOIN + PUBLICATION_JOIN
            + "WHERE p.userId = :userId AND pub.published = TRUE AND c.deletedAt IS NULL")
    List<UUID> findPublishedIdsOwnedBy(@Param("userId") Long userId);

    @Query("SELECT p.userId AS userId, c.deletedAt AS deletedAt FROM Planner p " + CONTENT_JOIN
            + "WHERE p.id = :id")
    Optional<PlannerOwnershipRow> findOwnershipById(@Param("id") UUID id);

    @Query("SELECT new org.danteplanner.backend.planner.dto.PlannerCoreInfo("
            + "p.id, p.userId, p.createdAt, a.usernameEpithet, a.usernameSuffix) "
            + "FROM Planner p JOIN UserProfile a ON a.id = p.userId WHERE p.id IN :ids")
    List<PlannerCoreInfo> findCoreInfoByIds(@Param("ids") Collection<UUID> ids);

    @Query("SELECT p.id FROM Planner p WHERE p.userId = :userId")
    List<UUID> findIdsByUserId(@Param("userId") Long userId);

    @Modifying
    @Query(value = "INSERT IGNORE INTO planner (id, user_id, planner_type, created_at)"
            + " VALUES (:id, :#{#owner.userId()}, :#{#type.name()}, :createdAt)", nativeQuery = true)
    int claim(@Param("owner") OwnedAccount owner, @Param("id") UUID id, @Param("type") PlannerType type,
            @Param("createdAt") Instant createdAt);
}
