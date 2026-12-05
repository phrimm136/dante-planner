package org.danteplanner.backend.comment.repository;

import org.springframework.data.repository.Repository;
import org.danteplanner.backend.comment.entity.PlannerCommentVote;
import org.danteplanner.backend.comment.entity.PlannerCommentVoteId;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.user.api.PurgeableAccount;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface PlannerCommentVoteRepository extends Repository<PlannerCommentVote, PlannerCommentVoteId> {

    Optional<PlannerCommentVote> findByCommentIdAndUserId(Long commentId, Long userId);

    @Query("""
        SELECT v.commentId FROM PlannerCommentVote v
        WHERE v.commentId IN :commentIds AND v.userId = :userId
        """)
    List<Long> findUpvotedCommentIds(
        @Param("commentIds") List<Long> commentIds,
        @Param("userId") Long userId
    );

    /**
     * MySQL forbids a subquery on the delete target table (error 1093), which a JPQL
     * {@code DELETE ... WHERE commentId IN (SELECT ...)} would emit.
     */
    @Modifying
    @Query(value = "DELETE v FROM planner_comment_votes v "
            + "JOIN planner_comment_votes s ON v.comment_id = s.comment_id "
            + "WHERE v.user_id = :#{#purged.userId()} AND s.user_id = :sentinelId",
            nativeQuery = true)
    int deleteVotesCollidingWithSentinel(@Param("purged") PurgeableAccount purged, @Param("sentinelId") Long sentinelId);

    @Modifying
    @Query("UPDATE PlannerCommentVote v SET v.userId = :sentinelId WHERE v.userId = :#{#purged.userId()}")
    int reassignUserVotes(@Param("purged") PurgeableAccount purged, @Param("sentinelId") Long sentinelId);

    @Modifying
    @Query(value = "INSERT IGNORE INTO planner_comment_votes (comment_id, user_id, vote_type) "
            + "VALUES (:commentId, :#{#voter.userId()}, :voteType)",
            nativeQuery = true)
    int insertIgnore(@Param("voter") UnrestrictedMember voter, @Param("commentId") Long commentId, @Param("voteType") String voteType);
}
