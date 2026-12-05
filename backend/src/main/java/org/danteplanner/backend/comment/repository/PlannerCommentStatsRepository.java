package org.danteplanner.backend.comment.repository;

import org.springframework.data.repository.Repository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.comment.entity.PlannerCommentStats;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;

public interface PlannerCommentStatsRepository extends Repository<PlannerCommentStats, Long> {

    @Modifying
    @Query(value = "INSERT INTO planner_comment_stats (comment_id) SELECT c.id FROM planner_comments c "
            + "WHERE c.id = :commentId AND c.user_id = :#{#author.userId()}",
            nativeQuery = true)
    int insertStats(@Param("author") UnrestrictedMember author, @Param("commentId") Long commentId);

    @Modifying
    @Query("UPDATE PlannerCommentStats s SET s.upvoteCount = s.upvoteCount + 1 WHERE s.commentId = :commentId"
            + " AND EXISTS (SELECT v FROM PlannerCommentVote v"
            + " WHERE v.commentId = :commentId AND v.userId = :#{#voter.userId()})")
    int incrementUpvoteCount(@Param("voter") UnrestrictedMember voter, @Param("commentId") Long commentId);

    @Query("SELECT s.upvoteCount FROM PlannerCommentStats s WHERE s.commentId = :commentId")
    int upvoteCountOf(@Param("commentId") Long commentId);
}
