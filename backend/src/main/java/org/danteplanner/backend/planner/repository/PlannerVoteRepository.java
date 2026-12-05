package org.danteplanner.backend.planner.repository;

import org.springframework.data.repository.Repository;
import org.danteplanner.backend.planner.entity.PlannerVote;
import org.danteplanner.backend.planner.entity.PlannerVoteId;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.user.api.PurgeableAccount;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PlannerVoteRepository extends Repository<PlannerVote, PlannerVoteId> {

    Optional<PlannerVote> findById(PlannerVoteId id);

    List<PlannerVote> findAll();

    boolean existsById(PlannerVoteId id);

    Optional<PlannerVote> findByUserIdAndPlannerId(Long userId, UUID plannerId);

    List<PlannerVote> findByUserIdAndPlannerIdIn(Long userId, List<UUID> plannerIds);

    /**
     * MySQL forbids a subquery on the delete target table
     * (error 1093), which a JPQL {@code DELETE ... WHERE plannerId IN (SELECT ...)} would emit.
     */
    @Modifying
    @Query(value = "DELETE v FROM planner_votes v "
            + "JOIN planner_votes s ON v.planner_id = s.planner_id "
            + "WHERE v.user_id = :#{#purged.userId()} AND s.user_id = :sentinelId",
            nativeQuery = true)
    int deleteVotesCollidingWithSentinel(@Param("purged") PurgeableAccount purged,
            @Param("sentinelId") Long sentinelId);

    @Modifying
    @Query("UPDATE PlannerVote v SET v.userId = :sentinelId WHERE v.userId = :#{#purged.userId()}")
    int reassignUserVotes(@Param("purged") PurgeableAccount purged, @Param("sentinelId") Long sentinelId);

    @Modifying
    @Query(value = "INSERT IGNORE INTO planner_votes (user_id, planner_id, vote_type, created_at) "
            + "VALUES (:#{#voter.userId()}, :plannerId, :voteType, :now)",
            nativeQuery = true)
    int insertIgnore(@Param("voter") UnrestrictedMember voter, @Param("plannerId") UUID plannerId,
            @Param("voteType") String voteType, @Param("now") Instant now);
}
