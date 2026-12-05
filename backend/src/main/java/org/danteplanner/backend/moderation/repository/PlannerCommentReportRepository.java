package org.danteplanner.backend.moderation.repository;

import org.springframework.data.repository.Repository;
import org.danteplanner.backend.moderation.entity.PlannerCommentReport;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.user.api.PurgeableAccount;

import java.util.Optional;

public interface PlannerCommentReportRepository extends Repository<PlannerCommentReport, Long>, PlannerCommentReportInserts {

    boolean existsByReporterIdAndCommentId(Long reporterId, Long commentId);

    Optional<PlannerCommentReport> findByReporterIdAndCommentId(Long reporterId, Long commentId);

    /**
     * Hard-delete sweep by owner (user account deletion): comment reports carry a no-action FK to
     * comments, so they must go before the comment cascade.
     */
    @Modifying
    @Query(value = "DELETE r FROM planner o STRAIGHT_JOIN planner_comments c ON c.planner_id = o.id"
            + " STRAIGHT_JOIN planner_comment_reports r ON r.comment_id = c.id"
            + " WHERE o.user_id = :#{#purged.userId()}", nativeQuery = true)
    int deleteAllOnPlannersOf(@Param("purged") PurgeableAccount purged);
}
