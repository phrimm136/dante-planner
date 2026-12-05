package org.danteplanner.backend.planner.repository;

import org.springframework.data.repository.Repository;
import org.danteplanner.backend.user.api.PurgeableAccount;
import java.util.UUID;
import java.util.List;
import java.util.Optional;

import org.danteplanner.backend.planner.entity.PlannerStats;
import org.danteplanner.backend.shared.lock.UnlockedByDecision;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PlannerStatsRepository extends Repository<PlannerStats, UUID> {

    Optional<PlannerStats> findById(UUID id);

    List<PlannerStats> findAllById(Iterable<UUID> ids);

    @Query("SELECT COALESCE(MAX(s.upvotes), 0) FROM PlannerStats s WHERE s.plannerId = :plannerId")
    int upvotesOf(@Param("plannerId") UUID plannerId);

    @Modifying(flushAutomatically = true)
    @UnlockedByDecision("an atomic counter on the stats row; no lock orders a count")
    @Query(value = "INSERT INTO planner_stats (planner_id, view_count, upvotes, comment_count) "
            + "VALUES (:plannerId, :delta, 0, 0) "
            + "ON DUPLICATE KEY UPDATE view_count = view_count + :delta", nativeQuery = true)
    void incrementViewCountBy(@Param("plannerId") UUID plannerId, @Param("delta") int delta);

    @Modifying(flushAutomatically = true)
    @UnlockedByDecision("an atomic counter on the stats row; no lock orders a count")
    @Query(value = "INSERT INTO planner_stats (planner_id, view_count, upvotes, comment_count) "
            + "VALUES (:plannerId, 0, 1, 0) "
            + "ON DUPLICATE KEY UPDATE upvotes = upvotes + 1", nativeQuery = true)
    void incrementUpvotes(@Param("plannerId") UUID plannerId);

    @Modifying(flushAutomatically = true)
    @UnlockedByDecision("an atomic counter on the stats row; no lock orders a count")
    @Query(value = "INSERT INTO planner_stats (planner_id, view_count, upvotes, comment_count) "
            + "VALUES (:plannerId, 0, 0, 1) "
            + "ON DUPLICATE KEY UPDATE comment_count = comment_count + 1", nativeQuery = true)
    void incrementCommentCount(@Param("plannerId") UUID plannerId);

    @Modifying(flushAutomatically = true)
    @UnlockedByDecision("an atomic counter on the stats row; no lock orders a count")
    @Query(value = "UPDATE planner_stats SET comment_count = comment_count - 1 "
            + "WHERE planner_id = :plannerId AND comment_count > 0", nativeQuery = true)
    void decrementCommentCount(@Param("plannerId") UUID plannerId);

    @Modifying
    @UnlockedByDecision("a once-only latch on the stats row, decided by its matched count")
    @Query(value = "UPDATE planner_stats SET recommended_notified_at = CURRENT_TIMESTAMP(6) "
            + "WHERE planner_id = :plannerId "
            + "AND upvotes >= :threshold "
            + "AND recommended_notified_at IS NULL", nativeQuery = true)
    int trySetRecommendedNotified(@Param("plannerId") UUID plannerId, @Param("threshold") int threshold);

    @Modifying
    @Query(value = "DELETE t FROM planner o STRAIGHT_JOIN planner_stats t ON t.planner_id = o.id"
            + " WHERE o.user_id = :#{#purged.userId()}", nativeQuery = true)
    int deleteAllOwnedBy(@Param("purged") PurgeableAccount purged);
}
